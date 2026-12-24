# Lets colcon build this Gradle project and installs it as a ROS 2 package
cmake_minimum_required(VERSION 3.8)
project(ros2_launch_kotlin NONE)
find_package(ament_cmake REQUIRED)

# The start scripts of the Gradle project that ros2 run and launch files can use
set(EXECUTABLES robot_launch talker)

set(GRADLE_BUILD_DIRECTORY ${CMAKE_CURRENT_BINARY_DIR}/gradle)
# Gradle checks itself what has changed
add_custom_target(gradle_build ALL
  COMMAND ./gradlew --no-daemon --console=plain
          --project-cache-dir ${CMAKE_CURRENT_BINARY_DIR}/gradle-cache
          -PcolconBuildDirectory=${GRADLE_BUILD_DIRECTORY} installDist
  WORKING_DIRECTORY ${CMAKE_CURRENT_SOURCE_DIR}
  VERBATIM)

install(DIRECTORY ${GRADLE_BUILD_DIRECTORY}/install/app DESTINATION share/${PROJECT_NAME} USE_SOURCE_PERMISSIONS)
install(DIRECTORY launch DESTINATION share/${PROJECT_NAME})

foreach(EXECUTABLE ${EXECUTABLES})
  file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/executables/${EXECUTABLE}
       "#!/bin/sh\nexec \"$(dirname \"$(readlink -f \"$0\")\")/../../share/${PROJECT_NAME}/app/bin/${EXECUTABLE}\" \"$@\"\n")
  install(PROGRAMS ${CMAKE_CURRENT_BINARY_DIR}/executables/${EXECUTABLE} DESTINATION lib/${PROJECT_NAME})
endforeach()

ament_package()
