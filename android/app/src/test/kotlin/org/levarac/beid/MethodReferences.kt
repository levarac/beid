package org.levarac.beid

import java.io.DataInputStream
import java.io.InputStream
import kotlin.test.assertEquals

/** Owner and name of every Methodref in the constant pool (JVM specification, section 4.4). */
internal fun methodReferences(stream: InputStream): List<Pair<String, String>> =
    methodReferencesWithDescriptors(stream).map { it.owner to it.name }

internal data class MethodReference(val owner: String, val name: String, val descriptor: String)

internal fun methodReferencesWithDescriptors(stream: InputStream): List<MethodReference> {
    val text = mutableMapOf<Int, String>()
    val classNameIndex = mutableMapOf<Int, Int>()
    val memberNameIndex = mutableMapOf<Int, Int>()
    val descriptorIndex = mutableMapOf<Int, Int>()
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
                3, 4, 9, 17, 18 -> input.readInt()
                5, 6 -> input.readLong()
                7 -> classNameIndex[index] = input.readUnsignedShort()
                8, 16, 19, 20 -> input.readUnsignedShort()
                // 11 is a call through an interface.
                10, 11 -> methods += input.readUnsignedShort() to input.readUnsignedShort()
                12 -> {
                    memberNameIndex[index] = input.readUnsignedShort()
                    descriptorIndex[index] = input.readUnsignedShort()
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
        MethodReference(
            text.getValue(classNameIndex.getValue(owner)),
            text.getValue(memberNameIndex.getValue(member)),
            text.getValue(descriptorIndex.getValue(member)),
        )
    }
}
