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

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * An action that starts a process.
 *
 * @param output "screen" shows the output. "log" (the default, like in Python) only shows stderr. The log file always has both.
 * @param cwd the working directory
 * @param env the whole environment, instead of the inherited one
 * @param additional_env variables added to the environment
 * @param prefix a command to put in front, for example "gdb -ex run --args"
 * @param respawn whether to start the process again when it exits
 * @param respawn_delay seconds to wait before that
 * @param respawn_max_retries how often to do that, or -1 for no limit
 * @param on_exit actions to run when the process exits
 * @param sigterm_timeout seconds between SIGINT and SIGTERM on shutdown
 * @param sigkill_timeout seconds between SIGTERM and SIGKILL on shutdown
 */
abstract class ExecuteLocal internal constructor(
   private val output: Any,
   private val cwd: Any?,
   private val env: Map<String, Any>?,
   private val additional_env: Map<String, Any>,
   private val prefix: Any?,
   private val respawn: Any,
   internal val respawn_delay: Double,
   internal val respawn_max_retries: Int,
   internal val on_exit: List<LaunchDescriptionEntity>,
   private val sigterm_timeout: Any,
   private val sigkill_timeout: Any,
   condition: Condition?
) : Action(condition) {
   internal abstract fun command(context: LaunchContext): List<String>

   internal open fun processName(context: LaunchContext, command: List<String>): String = Path.of(command.first()).fileName.toString()

   final override fun execute(context: LaunchContext) {
      val command = command(context)
      val environment = env?.mapValues { context.perform(it.value) } ?: context.environment
      val screen = when (val value = context.perform(output)) {
         "screen", "both" -> true
         "log" -> false
         else -> throw LaunchException("output must be \"screen\", \"log\" or \"both\", not \"$value\"")
      }
      context.launch_service.start(
         ProcessDescription(
            action = this,
            context = context,
            name = processName(context, command),
            command = (prefix?.let { splitCommand(context.perform(it)) } ?: emptyList()) + command,
            directory = cwd?.let { File(context.perform(it)) },
            environment = environment + additional_env.mapValues { context.perform(it.value) },
            screen = screen,
            respawn = context.performBoolean(respawn),
            sigtermTimeout = context.performSeconds(sigterm_timeout),
            sigkillTimeout = context.performSeconds(sigkill_timeout)
         )
      )
   }

   override fun describe_sub_entities() = on_exit
}

internal class ProcessDescription(
   val action: ExecuteLocal,
   val context: LaunchContext,
   val name: String,
   val command: List<String>,
   val directory: File?,
   val environment: Map<String, String>,
   val screen: Boolean,
   val respawn: Boolean,
   val sigtermTimeout: Double,
   val sigkillTimeout: Double
)

/** Runs any command. With `shell = true`, the command is joined and run by `sh`. See [ExecuteLocal] for the other parameters. */
class ExecuteProcess(
   private val cmd: List<Any>,
   private val name: Any? = null,
   private val shell: Boolean = false,
   output: Any = "log",
   cwd: Any? = null,
   env: Map<String, Any>? = null,
   additional_env: Map<String, Any> = emptyMap(),
   prefix: Any? = null,
   respawn: Any = false,
   respawn_delay: Double = 0.0,
   respawn_max_retries: Int = -1,
   on_exit: List<LaunchDescriptionEntity> = emptyList(),
   sigterm_timeout: Any = 5,
   sigkill_timeout: Any = 5,
   condition: Condition? = null
) : ExecuteLocal(output, cwd, env, additional_env, prefix, respawn, respawn_delay, respawn_max_retries, on_exit, sigterm_timeout, sigkill_timeout, condition) {
   init {
      require(cmd.isNotEmpty()) { "cmd must not be empty" }
   }

   override fun command(context: LaunchContext): List<String> {
      val words = cmd.map(context::perform)
      return if (shell) listOf("sh", "-c", words.joinToString(" ")) else words
   }

   override fun processName(context: LaunchContext, command: List<String>): String =
      name?.let(context::perform) ?: if (shell) context.perform(cmd.first()).substringBefore(' ').substringAfterLast('/') else super.processName(context, command)
}

/**
 * Runs a node of a ROS 2 package. See [ExecuteLocal] for the other parameters.
 *
 * @param package the package. It is a keyword in Kotlin, so write it with backticks. Without it, the executable is a path or
 *                a program on the PATH.
 * @param name the node name
 * @param namespace the node namespace
 * @param exec_name the label for the output
 * @param parameters maps of parameters, and paths of parameter files
 * @param remappings pairs of names, for example `"chatter" to "/robot/chatter"`
 * @param ros_arguments more arguments after `--ros-args`
 * @param arguments arguments for the program itself
 */
class Node(
   private val executable: Any,
   private val `package`: Any? = null,
   name: Any? = null,
   namespace: Any? = null,
   exec_name: Any? = null,
   parameters: List<Any> = emptyList(),
   remappings: List<Pair<Any, Any>> = emptyList(),
   ros_arguments: List<Any> = emptyList(),
   arguments: List<Any> = emptyList(),
   output: Any = "log",
   cwd: Any? = null,
   env: Map<String, Any>? = null,
   additional_env: Map<String, Any> = emptyMap(),
   prefix: Any? = null,
   respawn: Any = false,
   respawn_delay: Double = 0.0,
   respawn_max_retries: Int = -1,
   on_exit: List<LaunchDescriptionEntity> = emptyList(),
   sigterm_timeout: Any = 5,
   sigkill_timeout: Any = 5,
   condition: Condition? = null
) : RosNode(name, namespace, exec_name, parameters, remappings, ros_arguments, arguments, output, cwd, env, additional_env, prefix, respawn,
            respawn_delay, respawn_max_retries, on_exit, sigterm_timeout, sigkill_timeout, condition) {
   override fun program(context: LaunchContext): List<String> {
      val executableName = context.perform(executable)
      if (`package` == null) {
         return listOf(executableName)
      }
      val packageName = context.perform(`package`)
      val directory = findPackagePrefix(packageName, context.environment).resolve("lib").resolve(packageName)
      val file = directory.resolve(executableName)
      if (!Files.isRegularFile(file) || !Files.isExecutable(file)) {
         throw LaunchException("executable '$executableName' not found on the libexec directory '$directory'")
      }
      return listOf(file.toString())
   }
}

/**
 * Runs a Kotlin or Java node of the same program in its own JVM, without a ROS 2 package or installation. This has no
 * counterpart in Python. See [Node] for the other parameters.
 *
 * @param main_class the class with the main function. For `fun main` in `Talker.kt` of package `demo`, it is `demo.TalkerKt`.
 * @param jvm_arguments arguments for the JVM, for example `-Xmx256m`
 */
class JvmNode(
   private val main_class: String,
   private val jvm_arguments: List<Any> = emptyList(),
   name: Any? = null,
   namespace: Any? = null,
   exec_name: Any? = null,
   parameters: List<Any> = emptyList(),
   remappings: List<Pair<Any, Any>> = emptyList(),
   ros_arguments: List<Any> = emptyList(),
   arguments: List<Any> = emptyList(),
   output: Any = "log",
   cwd: Any? = null,
   env: Map<String, Any>? = null,
   additional_env: Map<String, Any> = emptyMap(),
   prefix: Any? = null,
   respawn: Any = false,
   respawn_delay: Double = 0.0,
   respawn_max_retries: Int = -1,
   on_exit: List<LaunchDescriptionEntity> = emptyList(),
   sigterm_timeout: Any = 5,
   sigkill_timeout: Any = 5,
   condition: Condition? = null
) : RosNode(name, namespace, exec_name ?: main_class.substringAfterLast('.'), parameters, remappings, ros_arguments, arguments, output, cwd, env,
            additional_env, prefix, respawn, respawn_delay, respawn_max_retries, on_exit, sigterm_timeout, sigkill_timeout, condition) {
   override fun program(context: LaunchContext): List<String> =
      listOf(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path")) +
      jvm_arguments.map(context::perform) + main_class
}

abstract class RosNode internal constructor(
   private val name: Any?,
   private val namespace: Any?,
   private val exec_name: Any?,
   private val parameters: List<Any>,
   private val remappings: List<Pair<Any, Any>>,
   private val ros_arguments: List<Any>,
   private val arguments: List<Any>,
   output: Any,
   cwd: Any?,
   env: Map<String, Any>?,
   additional_env: Map<String, Any>,
   prefix: Any?,
   respawn: Any,
   respawn_delay: Double,
   respawn_max_retries: Int,
   on_exit: List<LaunchDescriptionEntity>,
   sigterm_timeout: Any,
   sigkill_timeout: Any,
   condition: Condition?
) : ExecuteLocal(output, cwd, env, additional_env, prefix, respawn, respawn_delay, respawn_max_retries, on_exit, sigterm_timeout, sigkill_timeout, condition) {
   internal abstract fun program(context: LaunchContext): List<String>

   override fun processName(context: LaunchContext, command: List<String>): String =
      exec_name?.let(context::perform) ?: super.processName(context, command)

   override fun command(context: LaunchContext): List<String> {
      val command = (program(context) + arguments.map(context::perform)).toMutableList()
      command += "--ros-args"
      command += ros_arguments.map(context::perform)
      name?.let { command += listOf("-r", "__node:=${context.perform(it)}") }
      val fullNamespace = joinNamespaces(context.launch_configurations[ROS_NAMESPACE], namespace?.let(context::perform).orEmpty())
      if (fullNamespace.isNotEmpty()) {
         command += listOf("-r", "__ns:=" + if (fullNamespace.startsWith("/")) fullNamespace else "/$fullNamespace")
      }
      for (parameter in parameters) {
         val file = if (parameter is Map<*, *>) ParameterFiles.write(parameter, context).toString() else context.perform(parameter)
         if (!Files.isRegularFile(Path.of(file))) {
            throw LaunchException("parameter file '$file' does not exist")
         }
         command += listOf("--params-file", file)
      }
      remappings.forEach { (from, to) -> command += listOf("-r", "${context.perform(from)}:=${context.perform(to)}") }
      return command
   }
}
