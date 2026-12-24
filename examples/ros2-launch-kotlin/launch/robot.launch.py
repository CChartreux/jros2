"""Starts the Kotlin launch file (src/main/kotlin/us/ihmc/RobotLaunch.kt), because ros2 launch cannot read Kotlin."""
from launch import LaunchDescription
from launch.actions import ExecuteProcess, OpaqueFunction, Shutdown
from launch.substitutions import PathJoinSubstitution
from launch_ros.substitutions import FindPackagePrefix

PACKAGE = 'ros2_launch_kotlin'
EXECUTABLE = 'robot_launch'


def start(context):
    arguments = [f'{name}:={value}' for name, value in context.launch_configurations.items()]
    return [ExecuteProcess(
        cmd=[PathJoinSubstitution([FindPackagePrefix(PACKAGE), 'lib', PACKAGE, EXECUTABLE]), *arguments],
        output='screen',
        output_format='{line}',
        # The Kotlin launch file needs up to 10 s to stop its own processes
        sigterm_timeout='15',
        on_exit=[Shutdown()])]


def generate_launch_description():
    return LaunchDescription([OpaqueFunction(function=start)])
