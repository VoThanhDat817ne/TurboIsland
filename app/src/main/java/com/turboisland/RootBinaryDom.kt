package com.turboisland

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BinNode(
    var name: ByteArray,
    val attrs: MutableList<Pair<ByteArray, ByteArray>>,
    var value: ByteArray,
    val children: MutableList<BinNode>
) {
    val nameStr: String get() = String(name, Charsets.UTF_8)

    fun attrValue(key: String): String? {
        val kBytes = key.toByteArray(Charsets.UTF_8)
        return attrs.firstOrNull { it.first.contentEquals(kBytes) }
            ?.second?.let { String(it, Charsets.UTF_8) }
    }

    fun deepCopy(newName: String? = null): BinNode = BinNode(
        name = newName?.toByteArray(Charsets.UTF_8) ?: name.copyOf(),
        attrs = attrs.map { it.first.copyOf() to it.second.copyOf() }.toMutableList(),
        value = value.copyOf(),
        children = children.map { it.deepCopy() }.toMutableList()
    )

    fun findChild(targetName: String): BinNode? =
        children.firstOrNull { it.nameStr == targetName }

    fun replaceOrAddChild(targetName: String, replacement: BinNode) {
        val idx = children.indexOfFirst { it.nameStr == targetName }
        if (idx >= 0) {
            children[idx] = replacement
        } else {
            children.add(replacement)
        }
    }
}

object RootBinaryDom {

    fun parse(rawInput: ByteArray): BinNode? {
        val data = AovCodec.decompressIfNeeded(rawInput)
        if (!AovCodec.isPlainRoot(data)) return null
        return runCatching { parseNode(data, 0).first }.getOrNull()
    }

    fun serialize(root: BinNode): ByteArray {
        val out = ByteArrayOutputStream()
        writeNode(out, root)
        return out.toByteArray()
    }

    private fun parseNode(buf: ByteArray, pos: Int): Pair<BinNode, Int> {
        val nodeLen = readInt(buf, pos)
        val end = pos + nodeLen
        var cur = pos + 4

        val nameBlockLen = readInt(buf, cur)
        val name = buf.copyOfRange(cur + 4, cur + nameBlockLen)
        cur += nameBlockLen

        val attrBlockLen = readInt(buf, cur)
        val attrEnd = cur + attrBlockLen
        val attrs = mutableListOf<Pair<ByteArray, ByteArray>>()
        if (attrBlockLen > 4) {
            val attrCount = readInt(buf, cur + 4)
            var acur = cur + 8
            repeat(attrCount) {
                val alen = readInt(buf, acur)
                val aend = acur + alen
                val klen = readInt(buf, acur + 4)
                val k = buf.copyOfRange(acur + 8, acur + 4 + klen)
                val v = buf.copyOfRange(acur + 4 + klen, aend)
                attrs.add(k to v)
                acur = aend
            }
        }
        cur = attrEnd

        val valBlockLen = readInt(buf, cur)
        val value = buf.copyOfRange(cur + 4, cur + valBlockLen)
        cur += valBlockLen

        val children = mutableListOf<BinNode>()
        if (cur < end) {
            val childBlockLen = readInt(buf, cur)
            val childEnd = cur + childBlockLen
            if (childBlockLen > 4) {
                val childCount = readInt(buf, cur + 4)
                var ccur = cur + 8
                repeat(childCount) {
                    val (ch, nextPos) = parseNode(buf, ccur)
                    children.add(ch)
                    ccur = nextPos
                }
            }
            cur = childEnd
        }
        return BinNode(name, attrs, value, children) to end
    }

    private fun writeNode(out: ByteArrayOutputStream, node: BinNode) {
        val body = ByteArrayOutputStream()

        writeInt(body, 4 + node.name.size)
        body.write(node.name)

        if (node.attrs.isEmpty()) {
            writeInt(body, 4)
        } else {
            val attrBody = ByteArrayOutputStream()
            writeInt(attrBody, node.attrs.size)
            for ((k, v) in node.attrs) {
                val kBlockLen = 4 + k.size
                val aTotal = 4 + kBlockLen + v.size
                writeInt(attrBody, aTotal)
                writeInt(attrBody, kBlockLen)
                attrBody.write(k)
                attrBody.write(v)
            }
            val ab = attrBody.toByteArray()
            writeInt(body, 4 + ab.size)
            body.write(ab)
        }

        writeInt(body, 4 + node.value.size)
        body.write(node.value)

        if (node.children.isEmpty()) {
            writeInt(body, 4)
        } else {
            val chBody = ByteArrayOutputStream()
            writeInt(chBody, node.children.size)
            for (ch in node.children) {
                writeNode(chBody, ch)
            }
            val cb = chBody.toByteArray()
            writeInt(body, 4 + cb.size)
            body.write(cb)
        }

        val b = body.toByteArray()
        writeInt(out, 4 + b.size)
        out.write(b)
    }

    private fun readInt(buf: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(buf, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun writeInt(out: ByteArrayOutputStream, value: Int) {
        val b = ByteArray(4)
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putInt(value)
        out.write(b)
    }
}
