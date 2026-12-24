# Launch files in Kotlin

`jros2-launch-kotlin` starts nodes and other programs like a Python launch file, with the same names. It does not depend on
jros2, and it needs ROS 2 only to start nodes of ROS 2 packages and to include Python, XML or YAML launch files.

```kotlin
import us.ihmc.jros2.launch.*

fun generate_launch_description() = LaunchDescription(
   DeclareLaunchArgument("speed", default_value = "1.0", description = "Speed in m/s"),

   Node(
      `package` = "my_package", // a keyword in Kotlin, so it needs backticks
      executable = "talker",
      name = "my_talker",
      namespace = "/robot",
      parameters = listOf(mapOf("speed" to LaunchConfiguration("speed"))),
      remappings = listOf("chatter" to "/chatter"),
      output = "screen"
   ),
   ExecuteProcess(cmd = listOf("gz", "sim", "world.sdf")),
   IncludeLaunchDescription(
      PythonLaunchDescriptionSource(PathJoinSubstitution(listOf(FindPackageShare("nav2_bringup"), "launch", "navigation_launch.py"))),
      launch_arguments = mapOf("use_sim_time" to "true")
   )
)

fun main(args: Array<String>) = launch(generate_launch_description(), args)
```

It is a normal Kotlin program: start it from the IDE, or with `./gradlew run --args="speed:=2.0"`. `--show-args` lists the
launch arguments. Ctrl+C stops everything that it started: SIGINT, after 5 s SIGTERM, after 5 s more SIGKILL. The output of
all processes is also written to `launch.log` below `~/.ros/log`.

## Differences from Python

- Python lists are `listOf(...)`, dictionaries are `mapOf("a" to b)`, and pairs are `"a" to "b"`. `launch_arguments` is a map.
- `JvmNode(main_class = "demo.TalkerKt", ...)` has no counterpart in Python. It starts a Kotlin or Java node of the same
  program without a ROS 2 package.
- Python, XML and YAML launch files are included as a separate `ros2 launch` process, so what they set is not visible in the
  Kotlin launch file.
- jros2 nodes do not read ROS arguments (`--ros-args`) by themselves, so `name`, `namespace`, `parameters` and `remappings`
  have no effect on them. Pass values with `arguments`, as in the example. Nodes in C++ and Python use all of them.
- As in Python, `output` is `"log"` by default: standard output only goes to the log file.

Available are `LaunchDescription`, `LaunchService`, `Node`, `ExecuteProcess`, `IncludeLaunchDescription`,
`DeclareLaunchArgument`, `SetLaunchConfiguration`, `SetEnvironmentVariable`, `GroupAction`, `PushRosNamespace`, `TimerAction`,
`LogInfo`, `OpaqueFunction`, `Shutdown`, `RegisterEventHandler` with `OnProcessStart` and `OnProcessExit`, `IfCondition`,
`UnlessCondition`, `ParameterValue`, and the substitutions `LaunchConfiguration`, `EnvironmentVariable`, `TextSubstitution`,
`PathJoinSubstitution`, `FindPackageShare`, `FindPackagePrefix`, `FindExecutable` and `Command`. Composable nodes, lifecycle
nodes and `PythonExpression` are not available.

## colcon build and ros2 launch

`ros2 launch` only reads Python, XML and YAML files, and colcon does not build Gradle projects by itself. A ROS 2 package
needs three more files, which you can copy from [examples/ros2-launch-kotlin](../examples/ros2-launch-kotlin):

- `package.xml`: makes it a ROS 2 package
- `CMakeLists.txt`: runs Gradle and installs the start scripts
- `launch/robot.launch.py`: starts the Kotlin launch file and passes the launch arguments on

```bash
colcon build --packages-select ros2_launch_kotlin
source install/setup.bash
ros2 launch ros2_launch_kotlin robot.launch.py rate:=5.0
ros2 run ros2_launch_kotlin talker
```

After Ctrl+C, `ros2 launch` reports that `robot_launch` has died with exit code 130. This is how every JVM ends on Ctrl+C.
`ros2 launch --show-args` does not list the arguments of the Kotlin launch file; `ros2 run ros2_launch_kotlin robot_launch
--show-args` does.
