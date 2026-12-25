cmake_minimum_required(VERSION 3.21)
project(MyMail VERSION 0.1.0 LANGUAGES CXX)
find_package(Qt6 6.3 REQUIRED COMPONENTS Widgets)
find_program(CARGO cargo REQUIRED)
qt_add_executable(MyMail WIN32 main.cpp)
target_link_libraries(MyMail PRIVATE Qt6::Widgets)
target_compile_features(MyMail PRIVATE cxx_std_17)
set(core "${CMAKE_CURRENT_BINARY_DIR}/cargo/release/mymail-core${CMAKE_EXECUTABLE_SUFFIX}")
add_custom_target(mail_core ALL
    COMMAND "${CARGO}" build --locked --release --bin mymail-core
            --target-dir "${CMAKE_CURRENT_BINARY_DIR}/cargo"
    WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/../native/mail-desktop"
    BYPRODUCTS "${core}"
    VERBATIM)
add_dependencies(MyMail mail_core)
add_custom_target(stage_core ALL
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${core}" "$<TARGET_FILE_DIR:MyMail>"
    DEPENDS MyMail mail_core VERBATIM)
install(TARGETS MyMail RUNTIME DESTINATION bin)
install(PROGRAMS "${core}" DESTINATION bin)
if(UNIX AND NOT APPLE)
    install(FILES ../native/mail-desktop/app.smallthings.email.desktop DESTINATION share/applications)
endif()
