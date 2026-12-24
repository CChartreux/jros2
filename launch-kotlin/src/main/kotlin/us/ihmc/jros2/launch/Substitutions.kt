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
@file:Suppress("PropertyName", "FunctionName", "ConstructorParameterNaming", "LocalVariableName")

package us.ihmc.jros2.launch

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * A text that is only known while launching. As in Python, wherever a launch file takes a text, it takes a [String], a
 * [Path], a [Substitution], or a [List] of these, which are joined.
 */
fun interface Substitution {
   fun perform(context: LaunchContext): String
}

class TextSubstitution(private val text: String) : Substitution {
   override fun perform(context: LaunchContext) = text
}

/** The value of a launch argument. */
class LaunchConfiguration(private val variable_name: String, private val default: Any? = null) : Substitution {
   override fun perform(context: LaunchContext): String =
      context.launch_configurations[variable_name]
         ?: default?.let(context::perform)
         ?: throw LaunchException("launch configuration '$variable_name' does not exist")
}

class EnvironmentVariable(private val name: Any, private val default_value: Any? = null) : Substitution {
   override fun perform(context: LaunchContext): String {
      val variable = context.perform(name)
      return context.environment[variable]
         ?: default_value?.let(context::perform)
         ?: throw LaunchException("environment variable '$variable' does not exist")
   }
}

class PathJoinSubstitution(private val substitutions: List<Any>) : Substitution {
   override fun perform(context: LaunchContext): String =
      substitutions.map(context::perform).reduceOrNull { path, next -> Path.of(path).resolve(next).toString() } ?: ""
}

/** The install prefix of a ROS 2 package. */
class FindPackagePrefix(private val `package`: Any) : Substitution {
   override fun perform(context: LaunchContext) = findPackagePrefix(context.perform(`package`), context.environment).toString()
}

/** The share directory of a ROS 2 package. */
class FindPackageShare(private val `package`: Any) : Substitution {
   override fun perform(context: LaunchContext): String {
      val name = context.perform(`package`)
      return findPackagePrefix(name, context.environment).resolve("share").resolve(name).toString()
   }
}

/** The path of a program on the PATH. */
class FindExecutable(private val name: Any) : Substitution {
   override fun perform(context: LaunchContext): String {
      val program = context.perform(name)
      return context.environment["PATH"].orEmpty().split(File.pathSeparator)
         .filter { it.isNotEmpty() }
         .map { Path.of(it, program) }
         .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
         ?.toString()
         ?: throw LaunchException("executable '$program' not found on the PATH")
   }
}

/**
 * The output of a command, for example `Command(listOf("xacro ", path))`.
 *
 * @param on_stderr what to do if the command writes to stderr: "fail", "warn" or "ignore"
 */
class Command(private val command: Any, private val on_stderr: String = "fail") : Substitution {
   init {
      require(on_stderr in setOf("fail", "warn", "ignore")) { "on_stderr must be \"fail\", \"warn\" or \"ignore\", not \"$on_stderr\"" }
   }

   override fun perform(context: LaunchContext): String {
      val text = context.perform(command)
      val errorFile = Files.createTempFile("jros2_launch_command_", ".txt")
      try {
         val builder = ProcessBuilder(splitCommand(text)).redirectError(errorFile.toFile())
         builder.environment().apply { clear(); putAll(context.environment) }
         val process = try {
            builder.start()
         } catch (e: java.io.IOException) {
            throw LaunchException("cannot run command '$text': ${e.message}", e)
         }
         process.outputStream.close()
         val output = process.inputStream.bufferedReader().readText()
         val exitCode = process.waitFor()
         val errors = Files.readString(errorFile)
         if (exitCode != 0) {
            throw LaunchException("command '$text' failed with exit code $exitCode: $errors")
         }
         if (errors.isNotEmpty() && on_stderr == "fail") {
            throw LaunchException("command '$text' wrote to stderr (allow this with on_stderr = \"warn\"): $errors")
         }
         if (errors.isNotEmpty() && on_stderr == "warn") {
            context.launch_service.log("WARNING", "launch", "command '$text' wrote to stderr: $errors")
         }
         return output
      } finally {
         Files.deleteIfExists(errorFile)
      }
   }
}

/** The share directory of a ROS 2 package, as in `ament_index_python`. */
fun get_package_share_directory(package_name: String): String =
   findPackagePrefix(package_name, System.getenv()).resolve("share").resolve(package_name).toString()

internal fun findPackagePrefix(name: String, environment: Map<String, String>): Path {
   val prefixes = environment["AMENT_PREFIX_PATH"].orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() }
   return prefixes.map { Path.of(it) }.firstOrNull { Files.exists(it.resolve("share/ament_index/resource_index/packages").resolve(name)) }
      ?: throw LaunchException(
         if (prefixes.isEmpty()) "package '$name' not found: AMENT_PREFIX_PATH is not set. Source the setup file of ROS 2 or your workspace first"
         else "package '$name' not found, searching: $prefixes"
      )
}

/** Splits like a POSIX shell, without expansions. */
internal fun splitCommand(command: String): List<String> {
   val words = mutableListOf<String>()
   var word: StringBuilder? = null
   var quote: Char? = null
   var i = 0
   while (i < command.length) {
      val c = command[i++]
      when {
         quote != null && c == quote -> quote = null
         c == '\\' && quote != '\'' && i < command.length -> word = (word ?: StringBuilder()).append(command[i++])
         quote != null -> word = (word ?: StringBuilder()).append(c)
         c == '\'' || c == '"' -> {
            quote = c
            word = word ?: StringBuilder()
         }
         c.isWhitespace() -> {
            word?.let { words += it.toString() }
            word = null
         }
         else -> word = (word ?: StringBuilder()).append(c)
      }
   }
   if (quote != null) {
      throw LaunchException("no closing quotation in command '$command'")
   }
   word?.let { words += it.toString() }
   if (words.isEmpty()) {
      throw LaunchException("empty command")
   }
   return words
}
