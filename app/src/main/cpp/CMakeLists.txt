cmake_minimum_required(VERSION 3.22.1)
project("touchrelay")

add_executable(touchrelayd touchrelayd.cpp)
set_target_properties(touchrelayd PROPERTIES
    OUTPUT_NAME "touchrelayd"
    PREFIX "lib"
    SUFFIX ".so"
)
target_link_libraries(touchrelayd log m)
