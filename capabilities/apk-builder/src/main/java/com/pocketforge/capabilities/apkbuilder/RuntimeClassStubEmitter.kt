package com.pocketforge.capabilities.apkbuilder

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamically synthesizes valid JVM .class stub bytecode (Java 8 v52.0) directly from the
 * host Android runtime ClassLoader (java.*, android.app.*, android.widget.*, android.view.*, etc.)
 * so Eclipse ECJ can compile real Android apps 100% on-device WITHOUT bundling a 60MB android.jar!
 */
object RuntimeClassStubEmitter {
    private val cache = ConcurrentHashMap<String, ByteArray>()

    fun getClassBytes(binaryNameDots: String): ByteArray? {
        cache[binaryNameDots]?.let { return it }

        // ECJ may ask for a nested type using source-style dots (View.OnClickListener).
        // The JVM/ART binary name uses '$' (View$OnClickListener), so probe both forms
        // from the innermost nesting level outwards.
        val candidates = buildList {
            add(binaryNameDots)
            var dot = binaryNameDots.lastIndexOf('.')
            while (dot > 0) {
                add(binaryNameDots.substring(0, dot) + "$" + binaryNameDots.substring(dot + 1))
                dot = binaryNameDots.lastIndexOf('.', dot - 1)
            }
        }.distinct()

        for (candidate in candidates) {
            loadClassBytes(candidate)?.let { bytes ->
                cache[binaryNameDots] = bytes
                cache[candidate] = bytes
                return bytes
            }
        }
        return null
    }

    private fun loadClassBytes(binaryNameDots: String): ByteArray? {
        // 1. Try reading raw .class resource if running on desktop JVM (for unit tests)
        val resourcePath = binaryNameDots.replace('.', '/') + ".class"
        RuntimeClassStubEmitter::class.java.classLoader
            ?.getResourceAsStream(resourcePath)
            ?.use { stream ->
                val bytes = stream.readBytes()
                if (bytes.size > 8) return bytes
            }

        // 2. Reflect live class on Android ART BootClassLoader and emit JVM bytecode stub
        val clazz = runCatching { Class.forName(binaryNameDots, false, ClassLoader.getSystemClassLoader()) }
            .recoverCatching { Class.forName(binaryNameDots, false, RuntimeClassStubEmitter::class.java.classLoader) }
            .getOrNull()

        if (clazz != null) {
            return emitFromReflectedClass(clazz)
        }

        // 3. Fallback minimal Android SDK stubs when unit-testing on pure desktop JVM without Android runtime
        return SyntheticAndroidSdkStubs.generateIfAndroidSdkClass(binaryNameDots)
    }

    private fun emitFromReflectedClass(clazz: Class<*>): ByteArray {
        val cp = ConstantPoolBuilder()
        val internalName = TypeDesc.internalName(clazz)
        val thisClassIdx = cp.addClass(internalName)
        val superInternal = when {
            clazz.name == "java.lang.Object" -> null
            clazz.isInterface -> "java/lang/Object"
            else -> clazz.superclass?.let { TypeDesc.internalName(it) } ?: "java/lang/Object"
        }
        val superClassIdx = if (superInternal != null) cp.addClass(superInternal) else 0
        val interfaceIndices = clazz.interfaces.map { cp.addClass(TypeDesc.internalName(it)) }

        data class MemberEntry(val access: Int, val nameIdx: Int, val descIdx: Int, val constValueIdx: Int = 0)

        val fields = mutableListOf<MemberEntry>()
        for (f: Field in clazz.declaredFields) {
            if (f.isSynthetic) continue
            val mod = f.modifiers and (Modifier.PUBLIC or Modifier.PROTECTED or Modifier.PRIVATE or
                Modifier.STATIC or Modifier.FINAL or Modifier.VOLATILE or Modifier.TRANSIENT)
            if (!Modifier.isPublic(mod) && !Modifier.isProtected(mod)) continue
            fields += MemberEntry(
                access = mod,
                nameIdx = cp.addUtf8(f.name),
                descIdx = cp.addUtf8(TypeDesc.descriptor(f.type))
            )
        }

        val methods = mutableListOf<MemberEntry>()
        if (!clazz.isInterface) {
            for (ctor: Constructor<*> in clazz.declaredConstructors) {
                if (ctor.isSynthetic) continue
                val mod = ctor.modifiers and (Modifier.PUBLIC or Modifier.PROTECTED or Modifier.PRIVATE)
                if (!Modifier.isPublic(mod) && !Modifier.isProtected(mod)) continue
                val desc = "(" + ctor.parameterTypes.joinToString("") { TypeDesc.descriptor(it) } + ")V"
                methods += MemberEntry(mod, cp.addUtf8("<init>"), cp.addUtf8(desc))
            }
        }
        for (m: Method in clazz.declaredMethods) {
            if (m.isSynthetic || m.isBridge) continue
            var mod = m.modifiers and (Modifier.PUBLIC or Modifier.PROTECTED or Modifier.PRIVATE or
                Modifier.STATIC or Modifier.FINAL or Modifier.SYNCHRONIZED or Modifier.ABSTRACT)
            if (!Modifier.isPublic(mod) && !Modifier.isProtected(mod)) continue
            if (clazz.isInterface) mod = mod or Modifier.ABSTRACT or Modifier.PUBLIC
            val desc = "(" + m.parameterTypes.joinToString("") { TypeDesc.descriptor(it) } + ")" +
                TypeDesc.descriptor(m.returnType)
            methods += MemberEntry(mod, cp.addUtf8(m.name), cp.addUtf8(desc))
        }

        // ECJ resolves source-style nested types (Thread.UncaughtExceptionHandler,
        // View.OnClickListener) through the enclosing class's InnerClasses attribute.
        // Emit that metadata so the reflected stubs behave like real framework classes.
        data class InnerEntry(val innerIdx: Int, val outerIdx: Int, val nameIdx: Int, val flags: Int)
        val innerEntries = mutableListOf<InnerEntry>()
        val enclosingClass = clazz.enclosingClass
        if (enclosingClass != null && !clazz.isAnonymousClass) {
            innerEntries += InnerEntry(
                innerIdx = cp.addClass(TypeDesc.internalName(clazz)),
                outerIdx = cp.addClass(TypeDesc.internalName(enclosingClass)),
                nameIdx = cp.addUtf8(clazz.simpleName ?: ""),
                flags = clazz.modifiers and 0x761F
            )
        } else {
            for (nested in clazz.declaredClasses) {
                if (nested.isAnonymousClass || nested.isLocalClass) continue
                innerEntries += InnerEntry(
                    innerIdx = cp.addClass(TypeDesc.internalName(nested)),
                    outerIdx = cp.addClass(TypeDesc.internalName(clazz)),
                    nameIdx = cp.addUtf8(nested.simpleName),
                    flags = nested.modifiers and 0x761F
                )
            }
        }
        val innerClassesAttrNameIdx =
            if (innerEntries.isNotEmpty()) cp.addUtf8("InnerClasses") else 0

        val codeAttrNameIdx = cp.addUtf8("Code")

        val out = ByteArrayOutputStream(1024)
        val dos = DataOutputStream(out)
        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0) // minor
        dos.writeShort(52) // Java 8 major
        cp.writeTo(dos)

        var classAccess = clazz.modifiers and (
            Modifier.PUBLIC or Modifier.FINAL or Modifier.ABSTRACT or Modifier.INTERFACE or 0x2000 or 0x4000
        )
        if (!clazz.isInterface) classAccess = classAccess or 0x0020 // ACC_SUPER
        dos.writeShort(classAccess)
        dos.writeShort(thisClassIdx)
        dos.writeShort(superClassIdx)

        dos.writeShort(interfaceIndices.size)
        interfaceIndices.forEach { dos.writeShort(it) }

        dos.writeShort(fields.size)
        for (f in fields) {
            dos.writeShort(f.access)
            dos.writeShort(f.nameIdx)
            dos.writeShort(f.descIdx)
            dos.writeShort(0)
        }

        dos.writeShort(methods.size)
        for (m in methods) {
            dos.writeShort(m.access)
            dos.writeShort(m.nameIdx)
            dos.writeShort(m.descIdx)
            if ((m.access and Modifier.ABSTRACT) != 0) {
                dos.writeShort(0)
            } else {
                // Minimal 1-byte aconst_null + athrowing stub Code attribute (valid for javac/ecj symbol binding)
                dos.writeShort(1)
                dos.writeShort(codeAttrNameIdx)
                dos.writeInt(14) // max_stack(2)+max_locals(2)+code_len(4)+code(2)+exc_len(2)+attr_len(2)
                dos.writeShort(1)
                dos.writeShort(16)
                dos.writeInt(2)
                dos.writeByte(0x01) // aconst_null
                dos.writeByte(0xBF) // athrow
                dos.writeShort(0)
                dos.writeShort(0)
            }
        }
        if (innerEntries.isEmpty()) {
            dos.writeShort(0) // class attributes
        } else {
            dos.writeShort(1)
            dos.writeShort(innerClassesAttrNameIdx)
            dos.writeInt(2 + innerEntries.size * 8)
            dos.writeShort(innerEntries.size)
            for (entry in innerEntries) {
                dos.writeShort(entry.innerIdx)
                dos.writeShort(entry.outerIdx)
                dos.writeShort(entry.nameIdx)
                dos.writeShort(entry.flags)
            }
        }
        dos.flush()
        return out.toByteArray()
    }

    internal class ConstantPoolBuilder {
        private val entries = mutableListOf<ByteArray>()
        private val utf8Map = HashMap<String, Int>()
        private val classMap = HashMap<String, Int>()

        fun addUtf8(value: String): Int {
            utf8Map[value]?.let { return it }
            val baos = ByteArrayOutputStream()
            val dos = DataOutputStream(baos)
            dos.writeByte(1) // CONSTANT_Utf8
            dos.writeUTF(value)
            entries += baos.toByteArray()
            val idx = entries.size
            utf8Map[value] = idx
            return idx
        }

        fun addClass(internalName: String): Int {
            classMap[internalName]?.let { return it }
            val nameIdx = addUtf8(internalName)
            val baos = ByteArrayOutputStream(5)
            val dos = DataOutputStream(baos)
            dos.writeByte(7) // CONSTANT_Class
            dos.writeShort(nameIdx)
            entries += baos.toByteArray()
            val idx = entries.size
            classMap[internalName] = idx
            return idx
        }

        fun writeTo(dos: DataOutputStream) {
            dos.writeShort(entries.size + 1)
            for (entry in entries) dos.write(entry)
        }
    }

    private object TypeDesc {
        fun internalName(c: Class<*>): String = c.name.replace('.', '/')

        fun descriptor(c: Class<*>): String = when {
            c == Void.TYPE -> "V"
            c == Boolean::class.javaPrimitiveType -> "Z"
            c == Byte::class.javaPrimitiveType -> "B"
            c == Char::class.javaPrimitiveType -> "C"
            c == Short::class.javaPrimitiveType -> "S"
            c == Int::class.javaPrimitiveType -> "I"
            c == Long::class.javaPrimitiveType -> "J"
            c == Float::class.javaPrimitiveType -> "F"
            c == Double::class.javaPrimitiveType -> "D"
            c.isArray -> c.name.replace('.', '/')
            else -> "L${c.name.replace('.', '/')};"
        }
    }
}

/**
 * Provides essential Android framework class signatures when running JVM unit tests outside an Android device.
 */
internal object SyntheticAndroidSdkStubs {
    private data class MethodSig(val access: Int, val name: String, val desc: String)
    private data class FieldSig(val access: Int, val name: String, val desc: String)
    private data class ClassSpec(
        val internalName: String,
        val superName: String,
        val isInterface: Boolean = false,
        val interfaces: List<String> = emptyList(),
        val fields: List<FieldSig> = emptyList(),
        val methods: List<MethodSig> = listOf(MethodSig(Modifier.PUBLIC, "<init>", "()V"))
    )

    private val specs: Map<String, ClassSpec> by lazy {
        val pub = Modifier.PUBLIC
        val pubStaticFinal = Modifier.PUBLIC or Modifier.STATIC or Modifier.FINAL
        listOf(
            ClassSpec("android/os/Bundle", "java/lang/Object"),
            ClassSpec(
                "android/content/Context", "java/lang/Object",
                methods = listOf(
                    MethodSig(pub, "<init>", "()V"),
                    MethodSig(pub, "getPackageName", "()Ljava/lang/String;"),
                    MethodSig(pub, "sendBroadcast", "(Landroid/content/Intent;)V")
                )
            ),
            ClassSpec(
                "android/content/ContextWrapper", "android/content/Context",
                methods = listOf(
                    MethodSig(pub, "<init>", "(Landroid/content/Context;)V")
                )
            ),
            ClassSpec(
                "android/content/Intent", "java/lang/Object",
                methods = listOf(
                    MethodSig(pub, "<init>", "()V"),
                    MethodSig(pub, "<init>", "(Ljava/lang/String;)V"),
                    MethodSig(pub, "setPackage", "(Ljava/lang/String;)Landroid/content/Intent;"),
                    MethodSig(pub, "putExtra", "(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;")
                )
            ),
            ClassSpec(
                "android/app/Activity", "android/content/Context",
                methods = listOf(
                    MethodSig(pub, "<init>", "()V"),
                    MethodSig(Modifier.PROTECTED, "onCreate", "(Landroid/os/Bundle;)V"),
                    MethodSig(pub, "setContentView", "(Landroid/view/View;)V"),
                    MethodSig(pub, "setTitle", "(Ljava/lang/CharSequence;)V")
                )
            ),
            ClassSpec(
                "android/view/View", "java/lang/Object",
                methods = listOf(
                    MethodSig(pub, "<init>", "(Landroid/content/Context;)V"),
                    MethodSig(pub, "setPadding", "(IIII)V"),
                    MethodSig(pub, "setBackgroundColor", "(I)V"),
                    MethodSig(pub, "setOnClickListener", "(Landroid/view/View\$OnClickListener;)V")
                )
            ),
            ClassSpec(
                "android/view/View\$OnClickListener", "java/lang/Object",
                isInterface = true,
                methods = listOf(MethodSig(pub or Modifier.ABSTRACT, "onClick", "(Landroid/view/View;)V"))
            ),
            ClassSpec(
                "android/view/ViewGroup", "android/view/View",
                methods = listOf(
                    MethodSig(pub, "<init>", "(Landroid/content/Context;)V"),
                    MethodSig(pub, "addView", "(Landroid/view/View;)V")
                )
            ),
            ClassSpec(
                "android/widget/LinearLayout", "android/view/ViewGroup",
                fields = listOf(
                    FieldSig(pubStaticFinal, "VERTICAL", "I"),
                    FieldSig(pubStaticFinal, "HORIZONTAL", "I")
                ),
                methods = listOf(
                    MethodSig(pub, "<init>", "(Landroid/content/Context;)V"),
                    MethodSig(pub, "setOrientation", "(I)V"),
                    MethodSig(pub, "setGravity", "(I)V")
                )
            ),
            ClassSpec(
                "android/widget/ScrollView", "android/view/ViewGroup",
                methods = listOf(MethodSig(pub, "<init>", "(Landroid/content/Context;)V"))
            ),
            ClassSpec(
                "android/widget/TextView", "android/view/View",
                methods = listOf(
                    MethodSig(pub, "<init>", "(Landroid/content/Context;)V"),
                    MethodSig(pub, "setText", "(Ljava/lang/CharSequence;)V"),
                    MethodSig(pub, "getText", "()Ljava/lang/CharSequence;"),
                    MethodSig(pub, "setTextSize", "(F)V"),
                    MethodSig(pub, "setTextColor", "(I)V")
                )
            ),
            ClassSpec(
                "android/widget/Button", "android/widget/TextView",
                methods = listOf(MethodSig(pub, "<init>", "(Landroid/content/Context;)V"))
            ),
            ClassSpec(
                "android/widget/EditText", "android/widget/TextView",
                methods = listOf(
                    MethodSig(pub, "<init>", "(Landroid/content/Context;)V"),
                    MethodSig(pub, "setHint", "(Ljava/lang/CharSequence;)V")
                )
            ),
            ClassSpec(
                "android/widget/Toast", "java/lang/Object",
                fields = listOf(FieldSig(pubStaticFinal, "LENGTH_SHORT", "I"), FieldSig(pubStaticFinal, "LENGTH_LONG", "I")),
                methods = listOf(
                    MethodSig(pub or Modifier.STATIC, "makeText", "(Landroid/content/Context;Ljava/lang/CharSequence;I)Landroid/widget/Toast;"),
                    MethodSig(pub, "show", "()V")
                )
            ),
            ClassSpec(
                "android/graphics/Color", "java/lang/Object",
                methods = listOf(
                    MethodSig(pub or Modifier.STATIC, "parseColor", "(Ljava/lang/String;)I"),
                    MethodSig(pub or Modifier.STATIC, "rgb", "(III)I")
                )
            ),
            ClassSpec(
                "android/view/Gravity", "java/lang/Object",
                fields = listOf(FieldSig(pubStaticFinal, "CENTER", "I"), FieldSig(pubStaticFinal, "CENTER_HORIZONTAL", "I"))
            ),
            ClassSpec(
                "android/util/Log", "java/lang/Object",
                methods = listOf(
                    MethodSig(pub or Modifier.STATIC, "i", "(Ljava/lang/String;Ljava/lang/String;)I"),
                    MethodSig(pub or Modifier.STATIC, "e", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I")
                )
            )
        ).associateBy { it.internalName.replace('/', '.') }
    }

    fun generateIfAndroidSdkClass(dotsName: String): ByteArray? {
        val spec = specs[dotsName] ?: return null
        val cp = RuntimeClassStubEmitter.ConstantPoolBuilder()
        val thisIdx = cp.addClass(spec.internalName)
        val superIdx = cp.addClass(spec.superName)
        val ifaces = spec.interfaces.map { cp.addClass(it) }
        val fEntries = spec.fields.map { Triple(it.access, cp.addUtf8(it.name), cp.addUtf8(it.desc)) }
        val mEntries = spec.methods.map { Triple(it.access, cp.addUtf8(it.name), cp.addUtf8(it.desc)) }
        val codeIdx = cp.addUtf8("Code")

        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0)
        dos.writeShort(52)
        cp.writeTo(dos)
        dos.writeShort(if (spec.isInterface) (Modifier.PUBLIC or Modifier.ABSTRACT or Modifier.INTERFACE) else (Modifier.PUBLIC or 0x0020))
        dos.writeShort(thisIdx)
        dos.writeShort(superIdx)
        dos.writeShort(ifaces.size)
        ifaces.forEach { dos.writeShort(it) }
        dos.writeShort(fEntries.size)
        for ((acc, n, d) in fEntries) {
            dos.writeShort(acc); dos.writeShort(n); dos.writeShort(d); dos.writeShort(0)
        }
        dos.writeShort(mEntries.size)
        for ((acc, n, d) in mEntries) {
            dos.writeShort(acc); dos.writeShort(n); dos.writeShort(d)
            if ((acc and Modifier.ABSTRACT) != 0) {
                dos.writeShort(0)
            } else {
                dos.writeShort(1)
                dos.writeShort(codeIdx)
                dos.writeInt(14)
                dos.writeShort(1)
                dos.writeShort(16)
                dos.writeInt(2)
                dos.writeByte(0x01)
                dos.writeByte(0xBF)
                dos.writeShort(0)
                dos.writeShort(0)
            }
        }
        dos.writeShort(0)
        return baos.toByteArray()
    }
}
