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

/** Something that a [LaunchDescription] can contain. */
interface LaunchDescriptionEntity {
   fun visit(context: LaunchContext)

   /** The entities in this one, to find the launch arguments for `--show-args`. */
   fun describe_sub_entities(): List<LaunchDescriptionEntity> = emptyList()
}

/** What to launch, in this order. */
class LaunchDescription(val entities: List<LaunchDescriptionEntity>) : LaunchDescriptionEntity {
   constructor(vararg entities: LaunchDescriptionEntity) : this(entities.asList())

   override fun visit(context: LaunchContext) = entities.forEach { it.visit(context) }

   override fun describe_sub_entities() = entities
}

fun interface Condition {
   fun evaluate(context: LaunchContext): Boolean
}

/** True if the text is "true" or "1". */
class IfCondition(private val predicate_expression: Any) : Condition {
   override fun evaluate(context: LaunchContext) = context.performBoolean(predicate_expression)
}

/** True if the text is "false" or "0". */
class UnlessCondition(private val predicate_expression: Any) : Condition {
   override fun evaluate(context: LaunchContext) = !context.performBoolean(predicate_expression)
}

abstract class Action(private val condition: Condition? = null) : LaunchDescriptionEntity {
   final override fun visit(context: LaunchContext) {
      if (condition == null || condition.evaluate(context)) {
         execute(context)
      }
   }

   abstract fun execute(context: LaunchContext)
}

/** Declares an argument that is given as `name:=value` and read with [LaunchConfiguration]. Without a default it is required. */
class DeclareLaunchArgument(
   val name: String,
   val default_value: Any? = null,
   val description: String? = null,
   val choices: List<String>? = null,
   condition: Condition? = null
) : Action(condition) {
   override fun execute(context: LaunchContext) {
      val value = context.launch_configurations[name]
         ?: default_value?.let(context::perform)
         ?: throw LaunchException("required launch argument '$name' was not provided")
      if (choices != null && value !in choices) {
         throw LaunchException("launch argument '$name' is '$value' but must be one of $choices")
      }
      context.launch_configurations[name] = value
   }
}

class SetLaunchConfiguration(private val name: Any, private val value: Any, condition: Condition? = null) : Action(condition) {
   override fun execute(context: LaunchContext) {
      context.launch_configurations[context.perform(name)] = context.perform(value)
   }
}

/** Sets an environment variable for the processes started after it. */
class SetEnvironmentVariable(private val name: Any, private val value: Any, condition: Condition? = null) : Action(condition) {
   override fun execute(context: LaunchContext) {
      context.environment[context.perform(name)] = context.perform(value)
   }
}

class LogInfo(private val msg: Any, condition: Condition? = null) : Action(condition) {
   override fun execute(context: LaunchContext) = context.launch_service.log("INFO", "launch.user", context.perform(msg))
}

/**
 * Launch configurations, environment variables and namespaces set in a scoped group do not leave it.
 */
class GroupAction(
   private val actions: List<LaunchDescriptionEntity>,
   private val scoped: Boolean = true,
   private val launch_configurations: Map<String, Any> = emptyMap(),
   condition: Condition? = null
) : Action(condition) {
   override fun execute(context: LaunchContext) {
      val groupContext = if (scoped) context.copy() else context
      launch_configurations.mapValues { context.perform(it.value) }.let(groupContext.launch_configurations::putAll)
      actions.forEach { it.visit(groupContext) }
   }

   override fun describe_sub_entities() = actions
}

/** Adds a namespace to the nodes started after it. Use it in a [GroupAction]. */
class PushRosNamespace(private val namespace: Any, condition: Condition? = null) : Action(condition) {
   override fun execute(context: LaunchContext) {
      context.launch_configurations[ROS_NAMESPACE] = joinNamespaces(context.launch_configurations[ROS_NAMESPACE], context.perform(namespace))
   }
}

/** Runs actions after a period in seconds. */
class TimerAction(private val period: Any, private val actions: List<LaunchDescriptionEntity>, condition: Condition? = null) : Action(condition) {
   override fun execute(context: LaunchContext) {
      context.launch_service.schedule(context.performSeconds(period)) { actions.forEach { it.visit(context) } }
   }

   override fun describe_sub_entities() = actions
}

/** Runs Kotlin code while launching. The entities that it returns are launched. */
class OpaqueFunction(private val function: (LaunchContext) -> List<LaunchDescriptionEntity>?, condition: Condition? = null) : Action(condition) {
   override fun execute(context: LaunchContext) {
      function(context)?.forEach { it.visit(context) }
   }
}

/** Stops everything that was launched. */
class Shutdown(private val reason: Any = "reason not given", condition: Condition? = null) : Action(condition) {
   override fun execute(context: LaunchContext) = context.launch_service.shutdown(context.perform(reason))
}

/** The launch file for an [IncludeLaunchDescription]. */
abstract class LaunchDescriptionSource internal constructor(internal val location: Any)

class PythonLaunchDescriptionSource(launch_file_path: Any) : LaunchDescriptionSource(launch_file_path)

class XMLLaunchDescriptionSource(launch_file_path: Any) : LaunchDescriptionSource(launch_file_path)

class YAMLLaunchDescriptionSource(launch_file_path: Any) : LaunchDescriptionSource(launch_file_path)

class AnyLaunchDescriptionSource(launch_file_path: Any) : LaunchDescriptionSource(launch_file_path)

/**
 * Includes another launch file. A Kotlin [LaunchDescription] is launched directly. Python, XML and YAML launch files run in
 * their own `ros2 launch` process, so what they set is not visible here.
 */
class IncludeLaunchDescription private constructor(
   private val source: LaunchDescriptionSource?,
   private val launch_description: LaunchDescription?,
   private val launch_arguments: Map<String, Any>,
   condition: Condition?
) : Action(condition) {
   constructor(launch_description_source: LaunchDescriptionSource, launch_arguments: Map<String, Any> = emptyMap(), condition: Condition? = null)
      : this(launch_description_source, null, launch_arguments, condition)

   constructor(launch_description: LaunchDescription, launch_arguments: Map<String, Any> = emptyMap(), condition: Condition? = null)
      : this(null, launch_description, launch_arguments, condition)

   override fun execute(context: LaunchContext) {
      val arguments = launch_arguments.mapValues { context.perform(it.value) }
      if (launch_description != null) {
         context.launch_configurations.putAll(arguments)
         launch_description.visit(context)
         return
      }

      val file = context.perform(source!!.location)
      if (!Files.isRegularFile(Path.of(file))) {
         throw LaunchException("launch file '$file' does not exist")
      }
      // An included launch file sees the launch configurations of the file that includes it
      val command = listOf("ros2", "launch", file) + (context.launch_configurations + arguments).map { "${it.key}:=${it.value}" }
      // ros2 launch needs up to 10 s itself to stop its processes
      ExecuteProcess(command, name = Path.of(file).fileName.toString(), output = "screen", sigterm_timeout = 12).visit(context)
   }

   override fun describe_sub_entities() = listOfNotNull(launch_description)
}

/** Reacts to a process, see [OnProcessStart] and [OnProcessExit]. */
class RegisterEventHandler(private val event_handler: ProcessEventHandler, condition: Condition? = null) : Action(condition) {
   override fun execute(context: LaunchContext) = context.launch_service.register(event_handler, context)

   override fun describe_sub_entities() = event_handler.entities
}

sealed class ProcessEventHandler(internal val target_action: ExecuteLocal?, internal val entities: List<LaunchDescriptionEntity>)

/** Runs actions when the target (or any process, if null) has started. */
class OnProcessStart(target_action: ExecuteLocal? = null, on_start: List<LaunchDescriptionEntity>) : ProcessEventHandler(target_action, on_start)

/** Runs actions when the target (or any process, if null) has exited. */
class OnProcessExit(target_action: ExecuteLocal? = null, on_exit: List<LaunchDescriptionEntity>) : ProcessEventHandler(target_action, on_exit)

internal const val ROS_NAMESPACE = "ros_namespace"

internal fun joinNamespaces(base: String?, namespace: String): String = when {
   base.isNullOrEmpty() || namespace.startsWith("/") -> namespace
   namespace.isEmpty() -> base
   else -> base.trimEnd('/') + "/" + namespace
}
