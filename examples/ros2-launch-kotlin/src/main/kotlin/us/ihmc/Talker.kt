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

import std_msgs.String_
import us.ihmc.jros2.ROS2Node
import us.ihmc.jros2.ROS2Topic

/** Publishes on /chatter. The launch file passes the messages per second and the text in [args]. */
fun main(args: Array<String>) {
   val node = ROS2Node("kotlin_talker")
   val ownArguments = args.takeWhile { it != "--ros-args" } // Launch files add ROS arguments at the end
   val rate = ownArguments.getOrNull(0)?.toDouble() ?: 1.0
   val text = ownArguments.getOrNull(1) ?: "Hello"

   val publisher = node.createPublisher(ROS2Topic("chatter", String_::class.java))
   val message = String_()
   var count = 0
   while (true) { // Until Ctrl+C or the launch file stops it
      message.setData("$text ${++count}")
      publisher.publish(message)
      println("${node.fullyQualifiedName}: ${message.dataAsString}")
      Thread.sleep((1000 / rate).toLong())
   }
}
