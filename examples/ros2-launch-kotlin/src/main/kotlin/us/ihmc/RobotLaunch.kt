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
package us.ihmc

import us.ihmc.jros2.launch.DeclareLaunchArgument
import us.ihmc.jros2.launch.IfCondition
import us.ihmc.jros2.launch.JvmNode
import us.ihmc.jros2.launch.LaunchConfiguration
import us.ihmc.jros2.launch.LaunchDescription
import us.ihmc.jros2.launch.Node
import us.ihmc.jros2.launch.ParameterValue
import us.ihmc.jros2.launch.launch

/** The launch file. The names are the same as in a Python launch file. */
@Suppress("FunctionName")
fun generate_launch_description() = LaunchDescription(
   DeclareLaunchArgument("rate", default_value = "1.0", description = "Messages per second"),
   DeclareLaunchArgument("listener", default_value = "false", description = "Start the C++ listener too (needs ROS 2)"),

   // A node of this program. It runs without ROS 2.
   JvmNode(
      main_class = "us.ihmc.TalkerKt",
      name = "kotlin_talker",
      parameters = listOf(mapOf(
         "rate" to ParameterValue(LaunchConfiguration("rate"), value_type = Double::class),
         "text" to "Hello from Kotlin"
      )),
      output = "screen"
   ),

   // A node of a ROS 2 package
   Node(
      `package` = "demo_nodes_cpp",
      executable = "listener",
      name = "cpp_listener",
      output = "screen",
      condition = IfCondition(LaunchConfiguration("listener"))
   )
)

fun main(args: Array<String>) = launch(generate_launch_description(), args)
