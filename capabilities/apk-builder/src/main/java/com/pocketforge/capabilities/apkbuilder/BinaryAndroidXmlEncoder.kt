package com.pocketforge.capabilities.apkbuilder

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-Kotlin Android Binary XML (AXML `0x00080003`) Compiler.
 * Compiles plain-text `AndroidManifest.xml` into Android's native binary chunk format
 * (StringPool + ResourceIdMap + Namespace + Element chunks) with ZERO Linux container or external binary dependency!
 */
object BinaryAndroidXmlEncoder {

    private const val RES_XML_TYPE: Short = 0x0003
    private const val RES_STRING_POOL_TYPE: Short = 0x0001
    private const val RES_XML_RESOURCE_MAP_TYPE: Short = 0x0180
    private const val RES_XML_START_NAMESPACE_TYPE: Short = 0x0100
    private const val RES_XML_END_NAMESPACE_TYPE: Short = 0x0101
    private const val RES_XML_START_ELEMENT_TYPE: Short = 0x0102
    private const val RES_XML_END_ELEMENT_TYPE: Short = 0x0103

    private const val TYPE_STRING: Byte = 0x03
    private const val TYPE_INT_DEC: Byte = 0x10
    private const val TYPE_INT_BOOLEAN: Byte = 0x12

    private const val ANDROID_NS_URI = "http://schemas.android.com/apk/res/android"

    // Official Android Framework public attribute resource IDs (`android.R.attr.*`)
    private val ANDROID_ATTR_IDS = mapOf(
        "theme" to 0x01010000,
        "label" to 0x01010001,
        "icon" to 0x01010002,
        "name" to 0x01010003,
        "permission" to 0x01010006,
        "exported" to 0x01010010,
        "debuggable" to 0x0101000f,
        "configChanges" to 0x0101001f,
        "screenOrientation" to 0x0101001e,
        "launchMode" to 0x0101001d,
        "minSdkVersion" to 0x0101020c,
        "versionCode" to 0x0101021b,
        "versionName" to 0x0101021c,
        "targetSdkVersion" to 0x01010270,
        "allowBackup" to 0x01010280,
        "hardwareAccelerated" to 0x010102d3,
        "supportsRtl" to 0x010103af,
        "usesCleartextTraffic" to 0x010104ec,
        "enabled" to 0x0101000e,
        "process" to 0x01010011,
        "taskAffinity" to 0x01010012,
        "excludeFromRecents" to 0x01010017,
        "authorities" to 0x01010018,
        "grantUriPermissions" to 0x0101001b,
        "value" to 0x01010024,
        "resource" to 0x01010025,
        "mimeType" to 0x01010026,
        "scheme" to 0x01010027,
        "host" to 0x01010028,
        "windowSoftInputMode" to 0x0101022b,
        "noHistory" to 0x0101022d,
        "maxSdkVersion" to 0x01010271,
        "required" to 0x0101028e,
        "installLocation" to 0x010102b7,
        "largeHeap" to 0x0101035a
    )

    private data class ParsedAttr(
        val nsUri: String?,
        val localName: String,
        val rawValue: String,
        val attrResId: Int?
    )

    private data class ParsedNode(
        val name: String,
        val attrs: List<ParsedAttr>,
        val children: List<ParsedNode>
    )

    fun compileManifestXml(xmlText: String): ByteArray {
        val docFactory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = docFactory.newDocumentBuilder()
            .parse(ByteArrayInputStream(xmlText.toByteArray(Charsets.UTF_8)))
        val rootNode = parseDomElement(doc.documentElement)

        // Collect all strings: attribute names WITH android resource IDs MUST come first in StringPool!
        val resAttrNames = linkedMapOf<String, Int>()
        val otherStrings = linkedSetOf<String>()
        otherStrings += "android"
        otherStrings += ANDROID_NS_URI

        fun collectStrings(node: ParsedNode) {
            otherStrings += node.name
            for (attr in node.attrs) {
                if (attr.attrResId != null) {
                    resAttrNames[attr.localName] = attr.attrResId
                } else {
                    otherStrings += attr.localName
                }
                attr.nsUri?.let { otherStrings += it }
                otherStrings += attr.rawValue
            }
            node.children.forEach { collectStrings(it) }
        }
        collectStrings(rootNode)

        val orderedStrings = ArrayList<String>(resAttrNames.size + otherStrings.size)
        val resIdList = ArrayList<Int>(resAttrNames.size)
        for ((attrName, resId) in resAttrNames) {
            orderedStrings += attrName
            resIdList += resId
        }
        for (s in otherStrings) {
            if (s !in resAttrNames) orderedStrings += s
        }
        val strIndex = orderedStrings.withIndex().associate { it.value to it.index }

        val stringPoolChunk = buildUtf16StringPoolChunk(orderedStrings)
        val resourceMapChunk = buildResourceMapChunk(resIdList)
        val bodyChunks = ArrayList<ByteArray>()

        val prefixIdx = strIndex["android"] ?: -1
        val uriIdx = strIndex[ANDROID_NS_URI] ?: -1
        bodyChunks += buildNamespaceChunk(RES_XML_START_NAMESPACE_TYPE, prefixIdx, uriIdx)

        fun emitNodeChunks(node: ParsedNode) {
            bodyChunks += buildStartElementChunk(node, strIndex)
            node.children.forEach { emitNodeChunks(it) }
            bodyChunks += buildEndElementChunk(node.name, strIndex)
        }
        emitNodeChunks(rootNode)

        bodyChunks += buildNamespaceChunk(RES_XML_END_NAMESPACE_TYPE, prefixIdx, uriIdx)

        val totalSize = 8 + stringPoolChunk.size + resourceMapChunk.size + bodyChunks.sumOf { it.size }
        val out = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(RES_XML_TYPE)
        out.putShort(8) // header size
        out.putInt(totalSize)
        out.put(stringPoolChunk)
        out.put(resourceMapChunk)
        bodyChunks.forEach { out.put(it) }
        return out.array()
    }

    private fun parseDomElement(elem: Element): ParsedNode {
        val attrs = mutableListOf<ParsedAttr>()
        val namedMap = elem.attributes
        for (i in 0 until namedMap.length) {
            val item = namedMap.item(i)
            val nodeName = item.nodeName
            if (nodeName == "xmlns" || nodeName.startsWith("xmlns:")) continue
            val local = item.localName ?: nodeName.substringAfter(':')
            val ns = item.namespaceURI
            val resId = if (ns == ANDROID_NS_URI) ANDROID_ATTR_IDS[local] else null
            // Drop android int-typed attributes whose value we cannot encode as an integer
            // (e.g. "@integer/x" without resources.arsc) — a string there makes the system parser abort.
            if (ns == ANDROID_NS_URI && isIntegerTypedAttr(local) &&
                resolveEnumOrFlags(local, item.nodeValue) == null &&
                !(local in setOf("versionCode", "minSdkVersion", "targetSdkVersion", "maxSdkVersion") &&
                    item.nodeValue.trim().toIntOrNull() != null)
            ) {
                continue
            }
            attrs += ParsedAttr(nsUri = ns, localName = local, rawValue = item.nodeValue, attrResId = resId)
        }
        // Android PackageParser expects attributes with resource IDs sorted in ascending order of resource ID!
        val sortedAttrs = attrs.sortedWith(
            compareBy<ParsedAttr> { it.attrResId == null }.thenBy { it.attrResId ?: 0 }.thenBy { it.localName }
        )

        val kids = mutableListOf<ParsedNode>()
        val childNodes = elem.childNodes
        for (i in 0 until childNodes.length) {
            val child = childNodes.item(i)
            if (child.nodeType == Node.ELEMENT_NODE) {
                kids += parseDomElement(child as Element)
            }
        }
        return ParsedNode(elem.tagName, sortedAttrs, kids)
    }

    private fun buildUtf16StringPoolChunk(strings: List<String>): ByteArray {
        val encodedBlobs = strings.map { s ->
            val chars = s.toCharArray()
            val bb = ByteBuffer.allocate(2 + chars.size * 2 + 2).order(ByteOrder.LITTLE_ENDIAN)
            bb.putShort(chars.size.toShort())
            for (c in chars) bb.putChar(c)
            bb.putShort(0) // null terminator
            bb.array()
        }
        val headerSize = 28
        val offsetsSize = strings.size * 4
        val stringsStart = headerSize + offsetsSize
        val rawStringsLen = encodedBlobs.sumOf { it.size }
        val alignedStringsLen = (rawStringsLen + 3) and -4
        val chunkSize = stringsStart + alignedStringsLen

        val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(RES_STRING_POOL_TYPE)
        buf.putShort(headerSize.toShort())
        buf.putInt(chunkSize)
        buf.putInt(strings.size) // stringCount
        buf.putInt(0)            // styleCount
        buf.putInt(0)            // flags (0 = UTF-16)
        buf.putInt(stringsStart)
        buf.putInt(0)            // stylesStart

        var curOffset = 0
        for (blob in encodedBlobs) {
            buf.putInt(curOffset)
            curOffset += blob.size
        }
        for (blob in encodedBlobs) buf.put(blob)
        while (buf.position() < chunkSize) buf.put(0)
        return buf.array()
    }

    private fun buildResourceMapChunk(resIds: List<Int>): ByteArray {
        val size = 8 + resIds.size * 4
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(RES_XML_RESOURCE_MAP_TYPE)
        buf.putShort(8)
        buf.putInt(size)
        resIds.forEach { buf.putInt(it) }
        return buf.array()
    }

    private fun buildNamespaceChunk(type: Short, prefixIdx: Int, uriIdx: Int): ByteArray {
        val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(type)
        buf.putShort(16)
        buf.putInt(24)
        buf.putInt(1)  // lineNumber
        buf.putInt(-1) // comment
        buf.putInt(prefixIdx)
        buf.putInt(uriIdx)
        return buf.array()
    }

    private fun buildStartElementChunk(node: ParsedNode, strIndex: Map<String, Int>): ByteArray {
        val attrCount = node.attrs.size
        val chunkSize = 36 + attrCount * 20
        val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(RES_XML_START_ELEMENT_TYPE)
        buf.putShort(16) // ResXMLTree_node header
        buf.putInt(chunkSize)
        buf.putInt(1)    // lineNumber
        buf.putInt(-1)   // comment

        // ResXMLTree_attrExt
        buf.putInt(-1) // ns (-1 for no namespace on element tag)
        buf.putInt(strIndex[node.name] ?: -1)
        buf.putShort(20) // attributeStart
        buf.putShort(20) // attributeSize
        buf.putShort(attrCount.toShort())
        buf.putShort(0)  // idIndex
        buf.putShort(0)  // classIndex
        buf.putShort(0)  // styleIndex

        for (attr in node.attrs) {
            val nsIdx = attr.nsUri?.let { strIndex[it] } ?: -1
            val nameIdx = strIndex[attr.localName] ?: -1
            val strValIdx = strIndex[attr.rawValue] ?: -1

            val (dataType, dataVal, rawValIdx) = encodeTypedValue(attr.localName, attr.rawValue, strValIdx)
            buf.putInt(nsIdx)
            buf.putInt(nameIdx)
            buf.putInt(rawValIdx)
            buf.putShort(8) // typedValue size
            buf.put(0)      // res0
            buf.put(dataType)
            buf.putInt(dataVal)
        }
        return buf.array()
    }

    private fun buildEndElementChunk(name: String, strIndex: Map<String, Int>): ByteArray {
        val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(RES_XML_END_ELEMENT_TYPE)
        buf.putShort(16)
        buf.putInt(24)
        buf.putInt(1)
        buf.putInt(-1)
        buf.putInt(-1)
        buf.putInt(strIndex[name] ?: -1)
        return buf.array()
    }

    private fun encodeTypedValue(attrName: String, raw: String, strPoolIdx: Int): Triple<Byte, Int, Int> {
        if (raw.equals("true", ignoreCase = true) || raw.equals("false", ignoreCase = true)) {
            val bVal = if (raw.equals("true", ignoreCase = true)) -1 else 0
            return Triple(TYPE_INT_BOOLEAN, bVal, -1)
        }
        if (attrName in INT_ATTRS) {
            val iVal = raw.trim().toIntOrNull()
            if (iVal != null) return Triple(TYPE_INT_DEC, iVal, -1)
        }
        resolveEnumOrFlags(attrName, raw)?.let { (type, v) -> return Triple(type, v, -1) }
        return Triple(TYPE_STRING, strPoolIdx, strPoolIdx)
    }

    private const val TYPE_INT_HEX: Byte = 0x11

    private val INT_ATTRS = setOf("versionCode", "minSdkVersion", "targetSdkVersion", "maxSdkVersion")

    /** Android framework attributes that PackageParser reads as integers (enum / flag), never as strings. */
    private val ENUM_ATTRS: Map<String, Map<String, Int>> = mapOf(
        "screenOrientation" to mapOf(
            "unspecified" to -1, "landscape" to 0, "portrait" to 1, "user" to 2, "behind" to 3,
            "sensor" to 4, "nosensor" to 5, "sensorLandscape" to 6, "sensorPortrait" to 7,
            "reverseLandscape" to 8, "reversePortrait" to 9, "fullSensor" to 10,
            "userLandscape" to 11, "userPortrait" to 12, "fullUser" to 13, "locked" to 14
        ),
        "launchMode" to mapOf(
            "standard" to 0, "singleTop" to 1, "singleTask" to 2, "singleInstance" to 3,
            "singleInstancePerTask" to 4
        ),
        "installLocation" to mapOf("auto" to 0, "internalOnly" to 1, "preferExternal" to 2)
    )

    private val FLAG_ATTRS: Map<String, Map<String, Int>> = mapOf(
        "configChanges" to mapOf(
            "mcc" to 0x1, "mnc" to 0x2, "locale" to 0x4, "touchscreen" to 0x8, "keyboard" to 0x10,
            "keyboardHidden" to 0x20, "navigation" to 0x40, "orientation" to 0x80,
            "screenLayout" to 0x100, "uiMode" to 0x200, "screenSize" to 0x400,
            "smallestScreenSize" to 0x800, "density" to 0x1000, "layoutDirection" to 0x2000,
            "colorMode" to 0x4000, "grammaticalGender" to 0x8000,
            "fontWeightAdjustment" to 0x10000000, "fontScale" to 0x40000000
        ),
        "windowSoftInputMode" to mapOf(
            "stateUnspecified" to 0, "stateUnchanged" to 1, "stateHidden" to 2,
            "stateAlwaysHidden" to 3, "stateVisible" to 4, "stateAlwaysVisible" to 5,
            "adjustUnspecified" to 0, "adjustResize" to 0x10, "adjustPan" to 0x20, "adjustNothing" to 0x30
        )
    )

    /** Returns true for attributes Android parses as int enums/flags (strings there crash the system parser). */
    internal fun isIntegerTypedAttr(name: String): Boolean =
        name in ENUM_ATTRS || name in FLAG_ATTRS || name in INT_ATTRS

    internal fun resolveEnumOrFlags(attrName: String, raw: String): Pair<Byte, Int>? {
        val value = raw.trim()
        value.toIntOrNull()?.let { if (isIntegerTypedAttr(attrName)) return TYPE_INT_DEC to it }
        if (value.startsWith("0x", ignoreCase = true) && isIntegerTypedAttr(attrName)) {
            value.substring(2).toLongOrNull(16)?.let { return TYPE_INT_HEX to it.toInt() }
        }
        ENUM_ATTRS[attrName]?.let { table ->
            return table[value]?.let { TYPE_INT_DEC to it }
        }
        FLAG_ATTRS[attrName]?.let { table ->
            var acc = 0
            for (part in value.split('|').map { it.trim() }.filter { it.isNotEmpty() }) {
                acc = acc or (table[part] ?: return null)
            }
            return TYPE_INT_HEX to acc
        }
        return null
    }
}
