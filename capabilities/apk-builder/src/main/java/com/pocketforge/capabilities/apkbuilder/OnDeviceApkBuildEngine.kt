package com.pocketforge.capabilities.apkbuilder

import com.android.apksig.ApkSigner
import com.android.tools.r8.D8
import com.android.tools.r8.D8Command
import com.android.tools.r8.OutputMode
import com.pocketforge.core.common.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.eclipse.jdt.core.compiler.CategorizedProblem
import org.eclipse.jdt.internal.compiler.ClassFile
import org.eclipse.jdt.internal.compiler.CompilationResult
import org.eclipse.jdt.internal.compiler.Compiler
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies
import org.eclipse.jdt.internal.compiler.ICompilerRequestor
import org.eclipse.jdt.internal.compiler.batch.CompilationUnit
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit
import org.eclipse.jdt.internal.compiler.env.INameEnvironment
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Security
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable
data class CompilerDiagnostic(
    val filePath: String,
    val line: Int,
    val column: Int,
    val message: String,
    val isError: Boolean
)

@Serializable
data class ApkBuildResult(
    val success: Boolean,
    val projectName: String,
    val packageName: String,
    val signedApkPath: String? = null,
    val apkSizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val stagesCompleted: List<String> = emptyList(),
    val diagnostics: List<CompilerDiagnostic> = emptyList(),
    val summaryReport: String
)

/**
 * Pure On-Device Container-Free Android APK Build Engine.
 * Executes:
 * 1. Debug Crash Telemetry Probe auto-injection (closed-loop crash feedback without root!)
 * 2. Binary AndroidManifest.xml AXML encoding (`0x00080003`)
 * 3. Eclipse Compiler for Java (`ecj`) against live Android runtime ClassStubs
 * 4. Google `D8` bytecode-to-Dalvik `classes.dex` compilation
 * 5. 16KB Page-Aligned ZIP packaging (Android 15/16 16KB page size compliant)
 * 6. Google `ApkSigner` cryptographic v1 + v2 + v3 signing with on-device RSA-2048 X.509 certificate
 */
class OnDeviceApkBuildEngine(
    private val workspace: WorkspaceManager
) {
    private val _buildLogs = MutableStateFlow<List<String>>(emptyList())
    val buildLogs: StateFlow<List<String>> = _buildLogs.asStateFlow()

    init {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
    }

    fun scaffoldSampleProject(
        projectName: String,
        packageName: String,
        appTitle: String,
        customBodyFeature: String = "智能计数器与健康打卡"
    ): File {
        val safeFolder = projectName.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        val projectRoot = File(workspace.projectsDir, safeFolder).apply { mkdirs() }
        val pkgPath = packageName.replace('.', '/')
        val srcDir = File(projectRoot, "src/main/java/$pkgPath").apply { mkdirs() }
        val assetsDir = File(projectRoot, "src/main/assets").apply { mkdirs() }

        val manifestXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                package="$packageName"
                android:versionCode="1"
                android:versionName="1.0.0">

                <uses-sdk
                    android:minSdkVersion="30"
                    android:targetSdkVersion="36" />

                <application
                    android:label="$appTitle"
                    android:allowBackup="true"
                    android:supportsRtl="true"
                    android:hardwareAccelerated="true">

                    <activity
                        android:name="$packageName.MainActivity"
                        android:label="$appTitle"
                        android:exported="true">
                        <intent-filter>
                            <action android:name="android.intent.action.MAIN" />
                            <category android:name="android.intent.category.LAUNCHER" />
                        </intent-filter>
                    </activity>
                </application>
            </manifest>
        """.trimIndent()
        File(projectRoot, "src/main/AndroidManifest.xml").apply {
            parentFile?.mkdirs()
            writeText(manifestXml, Charsets.UTF_8)
        }

        val mainActivityJava = """
            package $packageName;

            import android.app.Activity;
            import android.graphics.Color;
            import android.os.Bundle;
            import android.view.Gravity;
            import android.view.View;
            import android.widget.Button;
            import android.widget.EditText;
            import android.widget.LinearLayout;
            import android.widget.ScrollView;
            import android.widget.TextView;
            import android.widget.Toast;

            public class MainActivity extends Activity {
                private int actionCounter = 0;

                @Override
                protected void onCreate(Bundle savedInstanceState) {
                    super.onCreate(savedInstanceState);
                    PocketForgeCrashProbe.install(this, "$packageName");

                    ScrollView scroll = new ScrollView(this);
                    scroll.setBackgroundColor(Color.parseColor("#0F172A"));

                    LinearLayout root = new LinearLayout(this);
                    root.setOrientation(LinearLayout.VERTICAL);
                    root.setGravity(Gravity.CENTER_HORIZONTAL);
                    root.setPadding(64, 96, 64, 96);

                    TextView badge = new TextView(this);
                    badge.setText("POCKETFORGE ON-DEVICE BUILD");
                    badge.setTextSize(12f);
                    badge.setTextColor(Color.parseColor("#38BDF8"));
                    root.addView(badge);

                    TextView title = new TextView(this);
                    title.setText("$appTitle");
                    title.setTextSize(26f);
                    title.setTextColor(Color.parseColor("#F8FAFC"));
                    title.setPadding(0, 24, 0, 16);
                    root.addView(title);

                    TextView subtitle = new TextView(this);
                    subtitle.setText("核心功能：$customBodyFeature\n纯手机端无容器直编 APK (16KB 对齐 + V2/V3 签名)");
                    subtitle.setTextSize(14f);
                    subtitle.setTextColor(Color.parseColor("#94A3B8"));
                    subtitle.setPadding(0, 0, 0, 48);
                    root.addView(subtitle);

                    final EditText noteInput = new EditText(this);
                    noteInput.setHint("输入实时数据或笔记...");
                    noteInput.setTextColor(Color.parseColor("#FFFFFF"));
                    noteInput.setBackgroundColor(Color.parseColor("#1E293B"));
                    noteInput.setPadding(36, 28, 36, 28);
                    root.addView(noteInput);

                    final TextView statusView = new TextView(this);
                    statusView.setText("当前执行计数：0 次");
                    statusView.setTextSize(18f);
                    statusView.setTextColor(Color.parseColor("#34D399"));
                    statusView.setPadding(0, 48, 0, 32);
                    root.addView(statusView);

                    Button actionBtn = new Button(this);
                    actionBtn.setText("立即记录并更新状态");
                    actionBtn.setBackgroundColor(Color.parseColor("#4F46E5"));
                    actionBtn.setTextColor(Color.parseColor("#FFFFFF"));
                    actionBtn.setPadding(48, 32, 48, 32);
                    actionBtn.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            actionCounter++;
                            CharSequence input = noteInput.getText();
                            String memo = (input != null && input.length() > 0) ? input.toString() : "默认打卡";
                            statusView.setText("当前执行计数：" + actionCounter + " 次 | 最近记录：" + memo);
                            Toast.makeText(MainActivity.this, "已更新: " + memo, Toast.LENGTH_SHORT).show();
                        }
                    });
                    root.addView(actionBtn);

                    scroll.addView(root);
                    setContentView(scroll);
                }
            }
        """.trimIndent()
        File(srcDir, "MainActivity.java").writeText(mainActivityJava, Charsets.UTF_8)
        File(assetsDir, "build_origin.json").writeText(
            """{"generator":"PocketForge-Commercial","containerFree":true,"package":"$packageName"}""",
            Charsets.UTF_8
        )
        return projectRoot
    }

    suspend fun compileAndSignProject(
        projectDir: File,
        injectCrashProbe: Boolean = true,
        cleanIntermediatesAfterSign: Boolean = false,
        onStageUpdate: (String) -> Unit = {}
    ): ApkBuildResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val stages = mutableListOf<String>()
        _buildLogs.value = emptyList()

        fun logStage(msg: String) {
            _buildLogs.value = _buildLogs.value + "[${System.currentTimeMillis() - startMs}ms] $msg"
            onStageUpdate(msg)
        }

        if (!projectDir.exists()) {
            return@withContext ApkBuildResult(
                success = false,
                projectName = projectDir.name,
                packageName = "unknown",
                summaryReport = "项目目录不存在: ${projectDir.absolutePath}"
            )
        }

        val manifestFile = File(projectDir, "src/main/AndroidManifest.xml")
            .takeIf { it.exists() }
            ?: File(projectDir, "AndroidManifest.xml")

        if (!manifestFile.exists()) {
            return@withContext ApkBuildResult(
                success = false,
                projectName = projectDir.name,
                packageName = "unknown",
                summaryReport = "缺少 AndroidManifest.xml: ${manifestFile.absolutePath}"
            )
        }

        val manifestRaw = manifestFile.readText(Charsets.UTF_8)
        val packageName = Regex("""package\s*=\s*"([^"]+)"""").find(manifestRaw)?.groupValues?.get(1)
            ?: "com.pocketforge.generated"

        val buildTmpDir = File(projectDir, "build_pocketforge").apply {
            deleteRecursively()
            mkdirs()
        }
        val classesOutDir = File(buildTmpDir, "classes").apply { mkdirs() }
        val dexOutDir = File(buildTmpDir, "dex").apply { mkdirs() }

        try {
            // Stage 1: Compile Binary AndroidManifest.xml
            logStage("Stage 1/5: 编译二进制 AndroidManifest.xml (AXML 0x00080003)...")
            val binaryManifestBytes = BinaryAndroidXmlEncoder.compileManifestXml(manifestRaw)
            stages += "AXML_MANIFEST_OK (${binaryManifestBytes.size}B)"

            // Stage 2: Inject Zero-Root Debug Crash Telemetry Probe if requested
            val srcRoot = File(projectDir, "src/main/java").takeIf { it.exists() } ?: projectDir
            if (injectCrashProbe) {
                ensureCrashProbeSource(srcRoot, packageName)
                stages += "CRASH_PROBE_INJECTED"
            }

            // Stage 3: Compile Java sources with Eclipse ECJ against RuntimeClassStubs
            logStage("Stage 2/5: 运行端侧 ECJ 字节码编译器...")
            val sourceFiles = srcRoot.walkTopDown()
                .filter { it.isFile && it.extension.equals("java", ignoreCase = true) }
                .toList()

            if (sourceFiles.isEmpty()) {
                return@withContext ApkBuildResult(
                    success = false,
                    projectName = projectDir.name,
                    packageName = packageName,
                    summaryReport = "未找到任何 .java 源码文件于 ${srcRoot.absolutePath}"
                )
            }

            val (compiledClasses, diagnostics) = compileWithOptionalVirtualShim(sourceFiles, buildTmpDir, packageName)
            val errors = diagnostics.filter { it.isError }
            if (errors.isNotEmpty() || compiledClasses.isEmpty()) {
                val errReport = buildString {
                    appendLine("ECJ 编译失败（共 ${errors.size} 处错误）：")
                    errors.forEach { d ->
                        appendLine("- ${d.filePath}:${d.line}:${d.column} -> ${d.message}")
                    }
                }
                logStage(errReport)
                return@withContext ApkBuildResult(
                    success = false,
                    projectName = projectDir.name,
                    packageName = packageName,
                    durationMs = System.currentTimeMillis() - startMs,
                    stagesCompleted = stages,
                    diagnostics = diagnostics,
                    summaryReport = errReport
                )
            }

            val classFilesOnDisk = ArrayList<java.nio.file.Path>()
            for ((relClassPath, bytes) in compiledClasses) {
                val outClassFile = File(classesOutDir, "$relClassPath.class")
                outClassFile.parentFile?.mkdirs()
                outClassFile.writeBytes(bytes)
                classFilesOnDisk.add(outClassFile.toPath())
            }
            stages += "ECJ_CLASS_COMPILE_OK (${compiledClasses.size} classes)"

            // Stage 4: Run Google D8 DEX Compiler
            logStage("Stage 3/5: 运行 Google D8 转换 Dalvik DEX 字节码...")
            val d8Cmd = D8Command.builder()
                .addProgramFiles(classFilesOnDisk)
                .setMinApiLevel(30)
                .setOutput(dexOutDir.toPath(), OutputMode.DexIndexed)
                .build()
            D8.run(d8Cmd)

            val dexFiles = dexOutDir.listFiles()?.filter { it.extension == "dex" }.orEmpty()
            if (dexFiles.isEmpty()) {
                throw IllegalStateException("D8 未产出 classes.dex 文件")
            }
            stages += "D8_DEX_OK (${dexFiles.sumOf { it.length() }}B)"

            // Stage 5: 16KB-Page-Aligned Unsigned APK Packaging
            logStage("Stage 4/5: 组装 16KB 页对齐 APK 容器...")
            val unsignedApk = File(buildTmpDir, "${projectDir.name}-unsigned.apk")
            val assetsDir = File(projectDir, "src/main/assets")
            packageAlignedApk(unsignedApk, binaryManifestBytes, dexFiles, assetsDir)
            stages += "APK_16KB_ALIGN_PACKAGED"

            // Stage 6: Sign APK with Google ApkSigner (v1 + v2 + v3)
            logStage("Stage 5/5: 执行 Google ApkSigner V1+V2+V3 密码学签名...")
            val signedApk = File(workspace.apkOutputDir, "${projectDir.name}-signed.apk")
            signApkWithV2V3(unsignedApk, signedApk)
            stages += "APKSIGNER_V1_V2_V3_SIGNED"
            if (cleanIntermediatesAfterSign) {
                runCatching { File(projectDir, "build_pocketforge").deleteRecursively() }
                stages += "AUTO_GC_CLEANED_INTERMEDIATES"
            }

            val totalElapsed = System.currentTimeMillis() - startMs
            val report = buildString {
                appendLine("APK 纯端侧构建签名成功！")
                appendLine("- 项目名称: ${projectDir.name}")
                appendLine("- 应用包名: `$packageName`")
                appendLine("- 输出路径: `${signedApk.absolutePath}`")
                appendLine("- 产物大小: ${signedApk.length() / 1024} KB")
                appendLine("- 构建耗时: ${totalElapsed} ms")
                appendLine("- 完成流水线: ${stages.joinToString(" -> ")}")
            }
            logStage("构建完成: ${signedApk.name} (${signedApk.length()} bytes)")

            ApkBuildResult(
                success = true,
                projectName = projectDir.name,
                packageName = packageName,
                signedApkPath = signedApk.absolutePath,
                apkSizeBytes = signedApk.length(),
                durationMs = totalElapsed,
                stagesCompleted = stages,
                diagnostics = diagnostics,
                summaryReport = report
            )
        } catch (t: Throwable) {
            val msg = "端侧 APK 构建流水线异常 (${t.javaClass.simpleName}): ${t.message}"
            logStage(msg)
            ApkBuildResult(
                success = false,
                projectName = projectDir.name,
                packageName = packageName,
                durationMs = System.currentTimeMillis() - startMs,
                stagesCompleted = stages,
                summaryReport = msg
            )
        }
    }

    private fun ensureCrashProbeSource(srcRoot: File, packageName: String) {
        val pkgDir = File(srcRoot, packageName.replace('.', '/')).apply { mkdirs() }
        val probeFile = File(pkgDir, "PocketForgeCrashProbe.java")
        if (probeFile.exists()) return
        probeFile.writeText(
            """
            package $packageName;

            import android.content.Context;
            import android.content.Intent;
            import android.util.Log;
            import java.io.PrintWriter;
            import java.io.StringWriter;

            /**
             * Auto-injected by PocketForge Builder so target APK crashes report full stack traces
             * back to the Agent Closed-Loop Verifier even WITHOUT Shizuku or Root!
             */
            public final class PocketForgeCrashProbe {
                public static void install(final Context context, final String pkgName) {
                    final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
                    Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                        @Override
                        public void uncaughtException(Thread thread, Throwable throwable) {
                            try {
                                StringWriter sw = new StringWriter();
                                throwable.printStackTrace(new PrintWriter(sw));
                                String trace = sw.toString();
                                Log.e("PocketForgeProbe", "CRASH in " + pkgName + ": " + trace);
                                Intent report = new Intent("com.pocketforge.agent.ACTION_TARGET_CRASH");
                                report.setPackage("com.pocketforge.agent");
                                report.putExtra("target_package", pkgName);
                                report.putExtra("stack_trace", trace);
                                context.sendBroadcast(report);
                            } catch (Throwable ignored) {
                            }
                            if (prev != null) {
                                prev.uncaughtException(thread, throwable);
                            }
                        }
                    });
                }
            }
            """.trimIndent(),
            Charsets.UTF_8
        )
    }

    /**
     * Generates a lightweight off-screen VirtualDisplay Activity shim in `buildTmpDir/virtual_shim`
     * (never modifying user source files on disk!) so compiled APKs can immediately execute inside
     * PocketForge's off-screen VirtualDisplay `Presentation` WITHOUT requiring Root or Shizuku!
     * Safely falls back to pure `sourceFiles` if custom `MainActivity` uses unsupported constructs.
     */
    private fun compileWithOptionalVirtualShim(
        sourceFiles: List<File>,
        buildTmpDir: File,
        packageName: String
    ): Pair<Map<String, ByteArray>, List<CompilerDiagnostic>> {
        val mainFile = sourceFiles.find { it.name == "MainActivity.java" }
            ?: return compileJavaWithEcj(sourceFiles)

        val rawMain = runCatching { mainFile.readText(Charsets.UTF_8) }.getOrDefault("")
        val extendsActivityRegex = Regex("""public\s+class\s+MainActivity\s+extends\s+(?:android\.app\.)?Activity\b""")
        if (!extendsActivityRegex.containsMatchIn(rawMain)) {
            return compileJavaWithEcj(sourceFiles)
        }

        val shimDir = File(buildTmpDir, "virtual_shim/${packageName.replace('.', '/')}").apply { mkdirs() }
        val baseJava = File(shimDir, "PocketForgeVirtualBase.java").apply {
            writeText(
                """
                package $packageName;

                import android.content.Context;
                import android.content.ContextWrapper;
                import android.os.Bundle;
                import android.view.View;

                public class PocketForgeVirtualBase extends ContextWrapper {
                    public View pocketForgeCapturedRoot;

                    public PocketForgeVirtualBase(Context base) {
                        super(base);
                    }

                    protected void onCreate(Bundle savedInstanceState) {
                    }

                    public void setContentView(View view) {
                        this.pocketForgeCapturedRoot = view;
                    }

                    public void setTitle(CharSequence title) {
                    }
                }
                """.trimIndent(),
                Charsets.UTF_8
            )
        }

        val balancedPreviewCode = rawMain
            .replaceFirst(
                Regex("""public\s+class\s+MainActivity\s+extends\s+(?:android\.app\.)?Activity\s*\{"""),
                "public class PocketForgeVirtualPreview extends PocketForgeVirtualBase {\n    public PocketForgeVirtualPreview(android.content.Context base) { super(base); }"
            )
            .replace("MainActivity.this", "PocketForgeVirtualPreview.this")

        val previewJava = File(shimDir, "PocketForgeVirtualPreview.java").apply {
            writeText(balancedPreviewCode, Charsets.UTF_8)
        }

        val withShim = compileJavaWithEcj(sourceFiles + listOf(baseJava, previewJava))
        val shimErrors = withShim.second.filter { it.isError }
        return if (shimErrors.isEmpty() && withShim.first.isNotEmpty()) {
            withShim
        } else {
            compileJavaWithEcj(sourceFiles)
        }
    }

    private fun compileJavaWithEcj(
        sourceFiles: List<File>
    ): Pair<Map<String, ByteArray>, List<CompilerDiagnostic>> {
        val sourceUnitMap = HashMap<String, ICompilationUnit>()
        val units = sourceFiles.map { file ->
            val code = file.readText(Charsets.UTF_8)
            val pkg = Regex("""^\s*package\s+([a-zA-Z0-9_.]+)\s*;""", RegexOption.MULTILINE)
                .find(code)?.groupValues?.get(1).orEmpty()
            val fqcn = if (pkg.isNotEmpty()) "$pkg.${file.nameWithoutExtension}" else file.nameWithoutExtension
            val cu = CompilationUnit(code.toCharArray(), file.absolutePath, "UTF-8")
            sourceUnitMap[fqcn] = cu
            cu
        }

        val knownPackages = HashSet<String>().apply {
            add("java"); add("java.lang"); add("java.io"); add("java.util"); add("java.net"); add("java.math")
            add("android"); add("android.app"); add("android.os"); add("android.content")
            add("android.view"); add("android.widget"); add("android.graphics"); add("android.util")
            for (fqcn in sourceUnitMap.keys) {
                val parts = fqcn.split('.')
                for (i in 1 until parts.size) {
                    add(parts.subList(0, i).joinToString("."))
                }
            }
        }

        val nameEnv = object : INameEnvironment {
            override fun findType(compoundTypeName: Array<CharArray>): NameEnvironmentAnswer? {
                val dots = compoundTypeName.joinToString(".") { String(it) }
                return lookupType(dots)
            }

            override fun findType(typeName: CharArray, packageName: Array<CharArray>): NameEnvironmentAnswer? {
                val pkg = packageName.joinToString(".") { String(it) }
                val dots = if (pkg.isEmpty()) String(typeName) else "$pkg.${String(typeName)}"
                return lookupType(dots)
            }

            private fun lookupType(dotsName: String): NameEnvironmentAnswer? {
                sourceUnitMap[dotsName]?.let { return NameEnvironmentAnswer(it, null) }
                val stubBytes = RuntimeClassStubEmitter.getClassBytes(dotsName) ?: return null
                val reader = ClassFileReader(stubBytes, "${dotsName.replace('.', '/')}.class".toCharArray(), true)
                return NameEnvironmentAnswer(reader, null)
            }

            override fun isPackage(parentPackageName: Array<CharArray>?, packageName: CharArray): Boolean {
                val parent = parentPackageName?.joinToString(".") { String(it) }.orEmpty()
                val candidate = if (parent.isEmpty()) String(packageName) else "$parent.${String(packageName)}"
                if (candidate in knownPackages) return true
                if (sourceUnitMap.containsKey(candidate)) return false
                if (RuntimeClassStubEmitter.getClassBytes(candidate) != null) return false
                // Check common java/android subpackages dynamically
                return candidate.startsWith("java.") || candidate.startsWith("javax.") ||
                    candidate.startsWith("android.") || candidate.startsWith("org.json")
            }

            override fun cleanup() = Unit
        }

        val compiledClasses = LinkedHashMap<String, ByteArray>()
        val diagnostics = ArrayList<CompilerDiagnostic>()

        val requestor = ICompilerRequestor { result: CompilationResult ->
            result.problems?.filterNotNull()?.forEach { prob: CategorizedProblem ->
                diagnostics += CompilerDiagnostic(
                    filePath = prob.originatingFileName?.let { String(it) }.orEmpty(),
                    line = prob.sourceLineNumber,
                    column = prob.sourceStart,
                    message = prob.message ?: "Compiler issue",
                    isError = prob.isError
                )
            }
            if (!result.hasErrors()) {
                result.classFiles?.filterNotNull()?.forEach { cf: ClassFile ->
                    val relPath = cf.compoundName.joinToString("/") { String(it) }
                    compiledClasses[relPath] = cf.bytes
                }
            }
        }

        val optionsMap = mapOf(
            CompilerOptions.OPTION_Source to CompilerOptions.VERSION_1_8,
            CompilerOptions.OPTION_Compliance to CompilerOptions.VERSION_1_8,
            CompilerOptions.OPTION_TargetPlatform to CompilerOptions.VERSION_1_8,
            CompilerOptions.OPTION_Encoding to "UTF-8",
            CompilerOptions.OPTION_LineNumberAttribute to CompilerOptions.GENERATE,
            CompilerOptions.OPTION_LocalVariableAttribute to CompilerOptions.GENERATE,
            CompilerOptions.OPTION_SourceFileAttribute to CompilerOptions.GENERATE
        )

        val compiler = Compiler(
            nameEnv,
            DefaultErrorHandlingPolicies.proceedWithAllProblems(),
            CompilerOptions(optionsMap),
            requestor,
            DefaultProblemFactory(Locale.US)
        )
        compiler.compile(units.toTypedArray())

        return compiledClasses to diagnostics
    }

    /**
     * Packages APK with 16KB alignment padding on STORED entries for Android 15/16 compatibility.
     */
    private fun packageAlignedApk(
        unsignedApk: File,
        binaryManifest: ByteArray,
        dexFiles: List<File>,
        assetsDir: File
    ) {
        var currentOffset = 0L

        FileOutputStream(unsignedApk).use { fos ->
            ZipOutputStream(fos).use { zos ->
                fun writeStoredAligned(entryName: String, data: ByteArray, alignment: Int) {
                    val nameBytesLen = entryName.toByteArray(Charsets.UTF_8).size
                    // Local header: 30 fixed bytes (includes the 2-byte extra-field length)
                    // + file name. A valid ZIP extra field is ID(2) + length(2) + payload.
                    // Use the Android alignment extra-field id (0xD935) so zipalign/apksig tolerate it.
                    val dataStartBase = currentOffset + 30 + nameBytesLen
                    val payloadLen = ((alignment - ((dataStartBase + 4) % alignment)) % alignment).toInt()
                    val extraLen = 4 + payloadLen
                    val extra = ByteArray(extraLen).apply {
                        this[0] = 0x35
                        this[1] = 0xD9.toByte()
                        this[2] = (payloadLen and 0xFF).toByte()
                        this[3] = ((payloadLen ushr 8) and 0xFF).toByte()
                    }

                    val crc = CRC32().apply { update(data) }.value
                    val entry = ZipEntry(entryName).apply {
                        method = ZipEntry.STORED
                        size = data.size.toLong()
                        compressedSize = data.size.toLong()
                        this.crc = crc
                        this.extra = extra
                    }
                    zos.putNextEntry(entry)
                    zos.write(data)
                    zos.closeEntry()
                    currentOffset = dataStartBase + extraLen + data.size
                }

                // 1. Binary AndroidManifest.xml (4-byte aligned STORED)
                writeStoredAligned("AndroidManifest.xml", binaryManifest, 4)

                // 2. classes*.dex (16KB page aligned STORED for fast direct mmap on Android 15+)
                dexFiles.sortedBy { it.name }.forEach { dex ->
                    writeStoredAligned(dex.name, dex.readBytes(), 16_384)
                }

                // 3. Optional assets/
                if (assetsDir.exists()) {
                    assetsDir.walkTopDown().filter { it.isFile }.forEach { asset ->
                        val rel = asset.relativeTo(assetsDir).path.replace('\\', '/')
                        writeStoredAligned("assets/$rel", asset.readBytes(), 4)
                    }
                }
            }
        }
    }

    private fun signApkWithV2V3(unsignedApk: File, signedApk: File) {
        val (privateKey, cert) = loadOrCreateSigningCredentials()
        val signerConfig = ApkSigner.SignerConfig.Builder(
            "POCKETFORGE_CERT",
            privateKey,
            listOf(cert)
        ).build()

        signedApk.parentFile?.mkdirs()
        if (signedApk.exists()) signedApk.delete()

        val apkSigner = ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(unsignedApk)
            .setOutputApk(signedApk)
            .setMinSdkVersion(24)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()

        apkSigner.sign()
    }

    private fun loadOrCreateSigningCredentials(): Pair<PrivateKey, X509Certificate> {
        val pkFile = File(workspace.keystoreDir, "pocketforge_release_rsa2048.pk8")
        val certFile = File(workspace.keystoreDir, "pocketforge_release_cert.der")

        if (pkFile.exists() && certFile.exists()) {
            val kf = KeyFactory.getInstance("RSA")
            val privKey = kf.generatePrivate(PKCS8EncodedKeySpec(pkFile.readBytes()))
            val cf = CertificateFactory.getInstance("X.509")
            val cert = cf.generateCertificate(certFile.inputStream()) as X509Certificate
            return privKey to cert
        }

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val keyPair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + 30L * 365 * 86_400_000L)
        val issuer = X500Name("CN=PocketForge Commercial Builder, OU=MobileAgent, O=PocketForge, C=CN")

        val certBuilder = JcaX509v3CertificateBuilder(
            issuer,
            BigInteger.valueOf(now),
            notBefore,
            notAfter,
            issuer,
            keyPair.public
        )
        val contentSigner = JcaContentSignerBuilder("SHA256withRSA")
            .build(keyPair.private)
        val certHolder = certBuilder.build(contentSigner)
        val cert = JcaX509CertificateConverter()
            .getCertificate(certHolder)

        pkFile.writeBytes(keyPair.private.encoded)
        certFile.writeBytes(cert.encoded)
        return keyPair.private to cert
    }
}
