package fgobot.script

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

object AxisBundle {

    const val FORMAT = "fgobot-axes"
    const val VERSION = 1

    fun serialize(axes: List<Axis>, exportedAt: String): String = buildJsonObject {
        put("format", FORMAT)
        put("version", VERSION)
        put("exportedAt", exportedAt)
        put("axes", JsonArray(axes.map { Json.parseToJsonElement(AxisParser.serialize(it)) }))
    }.toString()

    fun parse(text: String): List<Axis> {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw AxisFormatException("文件不是 JSON：${e.message}")
        }

        if (root !is JsonObject || "format" !in root) return listOf(AxisParser.parse(text))

        val format = root["format"]?.jsonPrimitive?.content
        if (format != FORMAT) {
            throw AxisFormatException("这不是本 App 的备份：format 是「$format」，应当是「$FORMAT」")
        }
        val version = root["version"]?.jsonPrimitive?.int
        if (version != VERSION) {
            throw AxisFormatException("备份的 version 是 $version，本版本只认识 $VERSION")
        }
        val axes = root["axes"]?.jsonArray
            ?: throw AxisFormatException("备份里没有 axes 字段")

        return axes.mapIndexed { i, element ->
            try {
                AxisParser.parse(element.toString())
            } catch (e: AxisFormatException) {
                throw AxisFormatException("第 ${i + 1} 条轴：${e.message}")
            }
        }
    }
}
