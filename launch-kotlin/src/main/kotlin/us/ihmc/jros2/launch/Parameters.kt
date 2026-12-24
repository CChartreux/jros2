/*
 *  Copyright 2026 Florida Institute for Human and Machine Cognition (IHMC)
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
@file:Suppress("PropertyName", "ConstructorParameterNaming")

package us.ihmc.jros2.launch

import java.nio.file.Files
import java.nio.file.Path
import kotlin.reflect.KClass

/**
 * A parameter value with a fixed type. A [LaunchConfiguration] is a text, so its type is guessed like in Python: `2` is an
 * integer and `2.0` a double. `ParameterValue(LaunchConfiguration("speed"), value_type = Double::class)` is always a double.
 *
 * @param value_type [String], [Int], [Long], [Float], [Double] or [Boolean], or null to guess
 */
class ParameterValue(internal val value: Any, internal val value_type: KClass<*>? = null)

internal object ParameterFiles {
   private val NUMBER_OR_BOOL = Regex("""[-+]?(\d+|(\d+\.\d*|\.\d+|\d+)([eE][-+]?\d+)?|\.inf|\.nan)|true|True|TRUE|false|False|FALSE""")
   private val SIMPLE_LIST = Regex("""\[[^\[\]{}:#&*!|>%@`\r\n]+]""")

   /** Writes a parameter file that applies to every node: it is only given to one. */
   fun write(parameters: Map<*, *>, context: LaunchContext): Path {
      val yaml = StringBuilder("/**:\n  ros__parameters:")
      val lines = mutableListOf<String>()
      addLines("", parameters, context, lines)
      if (lines.isEmpty()) {
         yaml.append(" {}\n")
      } else {
         yaml.append('\n')
         lines.forEach { yaml.append("    ").append(it).append('\n') }
      }
      val file = Files.createTempFile("launch_params_", ".yaml")
      file.toFile().deleteOnExit()
      return Files.writeString(file, yaml)
   }

   private fun addLines(prefix: String, parameters: Map<*, *>, context: LaunchContext, lines: MutableList<String>) {
      for ((key, value) in parameters) {
         val name = prefix + context.perform(key)
         if (value is Map<*, *>) {
            addLines("$name.", value, context, lines)
         } else {
            lines += "${quote(name)}: ${toYaml(name, value, context)}"
         }
      }
   }

   private fun toYaml(name: String, value: Any?, context: LaunchContext): String = when (value) {
      is String -> quote(value)
      is Path -> quote(value.toString())
      is Boolean, is Int, is Long, is Short, is Byte -> value.toString()
      is Double -> toYaml(value)
      is Float -> toYaml(value.toString().toDouble())
      is Substitution -> guess(context.perform(value))
      is ParameterValue -> toYaml(name, value, context)
      is BooleanArray -> value.joinToString(", ", "[", "]")
      is IntArray -> value.joinToString(", ", "[", "]")
      is LongArray -> value.joinToString(", ", "[", "]")
      is FloatArray -> value.joinToString(", ", "[", "]") { toYaml(it.toString().toDouble()) }
      is DoubleArray -> value.joinToString(", ", "[", "]") { toYaml(it) }
      is Array<*> -> toYaml(name, value.asList(), context)
      // Like in Python, a list with a substitution is a joined text and any other list is an array
      is List<*> -> if (value.any { it is Substitution }) guess(context.perform(value))
                    else value.joinToString(", ", "[", "]") { toYaml(name, it, context) }
      else -> throw LaunchException("unsupported value for parameter '$name': $value")
   }

   private fun toYaml(name: String, parameter: ParameterValue, context: LaunchContext): String {
      val type = parameter.value_type ?: return toYaml(name, parameter.value, context)
      val text = if (parameter.value is Number || parameter.value is Boolean) parameter.value.toString() else context.perform(parameter.value)
      return when (type) {
         String::class -> quote(text)
         Int::class, Long::class -> text.trim().toLongOrNull()?.toString()
         Float::class, Double::class -> text.trim().toDoubleOrNull()?.let { toYaml(it) }
         Boolean::class -> text.trim().lowercase().toBooleanStrictOrNull()?.toString()
         else -> throw LaunchException("unsupported value_type for parameter '$name': $type")
      } ?: throw LaunchException("cannot use '$text' for parameter '$name' of type ${type.simpleName}")
   }

   private fun toYaml(value: Double): String = when {
      value.isNaN() -> ".nan"
      value.isInfinite() -> if (value > 0) ".inf" else "-.inf"
      else -> value.toString()
   }

   private fun guess(text: String): String = if (NUMBER_OR_BOOL.matches(text) || SIMPLE_LIST.matches(text)) text else quote(text)

   private fun quote(text: String): String = buildString {
      append('"')
      for (c in text) {
         when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c == '\n' -> append("\\n")
            c == '\t' -> append("\\t")
            c == '\r' -> append("\\r")
            c < ' ' || c == '\u007f' -> append("\\x%02x".format(c.code))
            else -> append(c)
         }
      }
      append('"')
   }
}
