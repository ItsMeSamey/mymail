cmake_minimum_required(VERSION 3.21)
project(BetterMail VERSION 0.1.0 LANGUAGES CXX)
find_package(Qt6 6.3 REQUIRED COMPONENTS Widgets PrintSupport)
find_program(CARGO cargo REQUIRED)
set(shared_ui "${CMAKE_CURRENT_SOURCE_DIR}/../android/kotlin-ui")
set(shared_mail_ui "${shared_ui}/native/applications/bettermail")
if(NOT EXISTS "${shared_ui}/qt/include/smallthingz/desktop_ui.hpp")
    message(FATAL_ERROR "BetterMail requires the pinned shared desktop UI policy")
endif()
if(NOT EXISTS "${shared_mail_ui}/CMakeLists.txt" OR
   NOT EXISTS "${shared_mail_ui}/include/smallthingz/bettermail/reader.hpp")
    message(FATAL_ERROR "Initialize the pinned shared UI submodule, including BetterMail's native reader, before building")
endif()
add_subdirectory("${shared_mail_ui}" "${CMAKE_CURRENT_BINARY_DIR}/shared-mail-ui" EXCLUDE_FROM_ALL)
qt_add_executable(BetterMail WIN32 main.cpp)
target_include_directories(BetterMail PRIVATE "${shared_ui}/qt/include")
set(launcher "${CMAKE_CURRENT_SOURCE_DIR}/../android/artwork/launcher-mark.svg")
set_source_files_properties("${launcher}" PROPERTIES QT_RESOURCE_ALIAS launcher.svg)
qt_add_resources(BetterMail launcher PREFIX / FILES "${launcher}")
target_link_libraries(BetterMail PRIVATE Qt6::Widgets Qt6::PrintSupport SmallThingz::BetterMailDesktop)
target_compile_features(BetterMail PRIVATE cxx_std_17)
set(core "${CMAKE_CURRENT_BINARY_DIR}/cargo/release/bettermail-core${CMAKE_EXECUTABLE_SUFFIX}")
add_custom_target(mail_core ALL
    COMMAND "${CARGO}" build --locked --release --bin bettermail-core
            --target-dir "${CMAKE_CURRENT_BINARY_DIR}/cargo"
    WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/../crates/mail-client"
    BYPRODUCTS "${core}"
    VERBATIM)
add_dependencies(BetterMail mail_core)
add_custom_target(stage_core ALL
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${core}" "$<TARGET_FILE_DIR:BetterMail>"
    DEPENDS BetterMail mail_core VERBATIM)
install(TARGETS BetterMail RUNTIME DESTINATION bin)
install(PROGRAMS "${core}" DESTINATION bin)
if(UNIX AND NOT APPLE)
    install(FILES smallthingz.bettermail.desktop DESTINATION share/applications)
    install(FILES "${launcher}" DESTINATION share/icons/hicolor/scalable/apps RENAME smallthingz.bettermail.svg)
endif()

if(BUILD_TESTING)
    enable_testing()
    add_executable(unified_smoke unified_smoke.cpp)
    target_include_directories(unified_smoke PRIVATE "${shared_ui}/qt/include")
    target_link_libraries(unified_smoke PRIVATE Qt6::Widgets Qt6::PrintSupport SmallThingz::BetterMailDesktop)
    # The test launches itself as the fixture service. Never stage it beside BetterMail.
    set_target_properties(unified_smoke PROPERTIES OUTPUT_NAME bettermail-core
        RUNTIME_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/unified-test")
    add_test(NAME unified_inbox_three_owners COMMAND unified_smoke --smoke)
    set_tests_properties(unified_inbox_three_owners PROPERTIES TIMEOUT 15)
endif()
