package org.levarac.beid

import java.io.DataInputStream
import java.io.InputStream
import kotlin.test.assertEquals

/** Owner and name of every Methodref in the constant pool (JVM specification, section 4.4). */
internal fun methodReferences(stream: InputStream): List<Pair<String, String>> {
    val text = mutableMapOf<Int, String>()
    val classNameIndex = mutableMapOf<Int, Int>()
    val memberNameIndex = mutableMapOf<Int, Int>()
    val methods = mutableListOf<Pair<Int, Int>>()
    DataInputStream(stream.buffered()).use { input ->
        assertEquals(0xCAFEBABE.toInt(), input.readInt())
        input.readInt() // minor and major version
        val count = input.readUnsignedShort()
        var index = 1
        while (index < count) {
            val tag = input.readUnsignedByte()
            when (tag) {
                1 -> text[index] = input.readUTF()
                3, 4, 9, 11, 17, 18 -> input.readInt()
                5, 6 -> input.readLong()
                7 -> classNameIndex[index] = input.readUnsignedShort()
                8, 16, 19, 20 -> input.readUnsignedShort()
                10 -> methods += input.readUnsignedShort() to input.readUnsignedShort()
                12 -> {
                    memberNameIndex[index] = input.readUnsignedShort()
                    input.readUnsignedShort() // descriptor
                }
                15 -> {
                    input.readUnsignedByte()
                    input.readUnsignedShort()
                }
                else -> error("unknown constant pool tag $tag at $index")
            }
            // Long and Double constants take two entries.
            index += if (tag == 5 || tag == 6) 2 else 1
        }
    }
    return methods.map { (owner, member) ->
        text.getValue(classNameIndex.getValue(owner)) to text.getValue(memberNameIndex.getValue(member))
    }
}
