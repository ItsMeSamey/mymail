cmake_minimum_required(VERSION 3.21)
project(MyMail VERSION 0.1.0 LANGUAGES CXX)
find_package(Qt6 6.3 REQUIRED COMPONENTS Widgets PrintSupport Network)
find_program(CARGO cargo REQUIRED)
set(shared_ui "${CMAKE_CURRENT_SOURCE_DIR}/../android/kotlin-ui")
set(shared_mail_ui "${shared_ui}/native/applications/bettermail")
if(NOT EXISTS "${shared_ui}/qt/include/smallthingz/desktop_ui.hpp")
    message(FATAL_ERROR "MyMail requires the pinned shared desktop UI policy")
endif()
if(NOT EXISTS "${shared_mail_ui}/CMakeLists.txt" OR
   NOT EXISTS "${shared_mail_ui}/include/smallthingz/bettermail/reader.hpp")
    message(FATAL_ERROR "Initialize the pinned shared UI submodule, including MyMail's native reader, before building")
endif()
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory("${shared_mail_ui}" "${CMAKE_CURRENT_BINARY_DIR}/shared-mail-ui" EXCLUDE_FROM_ALL)
# The Rust executable remains headless. Only a GUI launch loads this
# actual presentation library at its fixed bin/../lib/mymail location.
qt_add_library(mymail_gui SHARED main.cpp)
target_include_directories(mymail_gui PRIVATE "${shared_ui}/qt/include")
set(launcher "${CMAKE_CURRENT_SOURCE_DIR}/desktop-launcher.svg")
set_source_files_properties("${launcher}" PROPERTIES QT_RESOURCE_ALIAS launcher.svg)
qt_add_resources(mymail_gui launcher PREFIX / FILES "${launcher}")
target_link_libraries(mymail_gui PRIVATE Qt6::Widgets Qt6::Network Qt6::PrintSupport SmallThingz::BetterMailDesktop)
target_compile_features(mymail_gui PRIVATE cxx_std_17)
# Rust already strips its release binary. Strip only the final Linux release
# GUI DSO at link time, keeping its dynamic entry and dependencies intact.
if(CMAKE_SYSTEM_NAME STREQUAL "Linux")
    target_link_options(mymail_gui PRIVATE "$<$<CONFIG:Release>:LINKER:-s>")
endif()
set_target_properties(mymail_gui PROPERTIES OUTPUT_NAME "mymail-gui"
    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/lib/mymail/$<0:>"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/lib/mymail/$<0:>")
if(WIN32)
    set_target_properties(mymail_gui PROPERTIES PREFIX "")
endif()
set(core "${CMAKE_CURRENT_BINARY_DIR}/cargo/release/mymail${CMAKE_EXECUTABLE_SUFFIX}")
set(mail_executable "${CMAKE_CURRENT_BINARY_DIR}/bin/mymail${CMAKE_EXECUTABLE_SUFFIX}")
add_custom_target(mail_core ALL
    COMMAND "${CARGO}" build --locked --release --bin mymail
            --target-dir "${CMAKE_CURRENT_BINARY_DIR}/cargo"
    WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/../crates/mail-client"
    BYPRODUCTS "${core}"
    VERBATIM)
add_custom_target(mymail ALL
    COMMAND "${CMAKE_COMMAND}" -E make_directory "${CMAKE_CURRENT_BINARY_DIR}/bin"
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${core}" "${mail_executable}"
    DEPENDS mail_core mymail_gui VERBATIM)
install(PROGRAMS "${mail_executable}" DESTINATION bin)
install(TARGETS mymail_gui LIBRARY DESTINATION lib/mymail RUNTIME DESTINATION lib/mymail)
if(UNIX AND NOT APPLE)
    install(FILES smallthingz.bettermail.desktop DESTINATION share/applications)
    install(FILES "${launcher}" DESTINATION share/icons/hicolor/scalable/apps RENAME smallthingz.bettermail.svg)
endif()

if(BUILD_TESTING)
    enable_testing()
    find_package(Qt6 6.3 REQUIRED COMPONENTS Test)
    add_executable(single_instance_checks single_instance_checks.cpp)
    target_link_libraries(single_instance_checks PRIVATE Qt6::Network)
    add_test(NAME single_instance_forwarding COMMAND single_instance_checks)
    add_executable(core_process_checks core_process_checks.cpp)
    target_link_libraries(core_process_checks PRIVATE Qt6::Core)
    add_dependencies(core_process_checks mymail)
    add_test(NAME mailbox_core_self_exec COMMAND core_process_checks "${mail_executable}")
    set_tests_properties(mailbox_core_self_exec PROPERTIES TIMEOUT 20)

    # Execute the real GUI and Rust worker against a disposable Maildir.
    if(UNIX)
        add_executable(maildir_integration_checks maildir_integration_checks.cpp)
        target_include_directories(maildir_integration_checks PRIVATE "${shared_ui}/qt/include")
        target_link_libraries(maildir_integration_checks PRIVATE mymail_gui Qt6::Widgets Qt6::Test SmallThingz::BetterMailDesktop)
        target_compile_features(maildir_integration_checks PRIVATE cxx_std_17)
        add_dependencies(maildir_integration_checks mymail)
        add_test(NAME real_maildir_window COMMAND maildir_integration_checks "${mail_executable}")
        set_tests_properties(real_maildir_window PROPERTIES TIMEOUT 60)
        # Packaging disables RPATH. Only the test driver links the GUI directly.
        if(CMAKE_SKIP_RPATH AND CMAKE_SYSTEM_NAME STREQUAL "Linux")
            if(CMAKE_VERSION VERSION_GREATER_EQUAL 3.22)
                set_property(TEST real_maildir_window PROPERTY ENVIRONMENT_MODIFICATION
                    "LD_LIBRARY_PATH=path_list_prepend:$<TARGET_FILE_DIR:mymail_gui>")
            else()
                set_property(TEST real_maildir_window PROPERTY ENVIRONMENT
                    "LD_LIBRARY_PATH=$<TARGET_FILE_DIR:mymail_gui>:$ENV{LD_LIBRARY_PATH}")
            endif()
        endif()
    endif()

    # Each window test launches itself as the service. Never stage it beside mymail.
    foreach(test IN ITEMS interaction_checks delete_checks archive_checks add_account_checks launch_checks unified_smoke saved_draft_checks)
        add_executable(${test} ${test}.cpp)
        target_include_directories(${test} PRIVATE "${shared_ui}/qt/include")
        target_link_libraries(${test} PRIVATE Qt6::Widgets Qt6::Network Qt6::PrintSupport SmallThingz::BetterMailDesktop)
        target_compile_definitions(${test} PRIVATE BETTERMAIL_FIXTURE_CORE)
    endforeach()
    target_link_libraries(interaction_checks PRIVATE Qt6::Test)
    target_link_libraries(launch_checks PRIVATE Qt6::Test)
    target_link_libraries(add_account_checks PRIVATE Qt6::Test)
    add_test(NAME mailbox_add_account COMMAND add_account_checks --smoke)
    set_tests_properties(mailbox_add_account PROPERTIES TIMEOUT 30)
    add_test(NAME mailbox_relaunch COMMAND launch_checks --smoke)
    set_tests_properties(mailbox_relaunch PROPERTIES TIMEOUT 30)
    add_test(NAME mailbox_deletions COMMAND delete_checks --smoke)
    set_tests_properties(mailbox_deletions PROPERTIES TIMEOUT 25)
    add_test(NAME mailbox_archives COMMAND archive_checks --smoke)
    set_tests_properties(mailbox_archives PROPERTIES TIMEOUT 25)
    add_test(NAME mailbox_interactions COMMAND interaction_checks --smoke)
    set_tests_properties(mailbox_interactions PROPERTIES TIMEOUT 25)
    add_test(NAME saved_draft_edits COMMAND saved_draft_checks --smoke)
    set_tests_properties(saved_draft_edits PROPERTIES TIMEOUT 20)
    add_test(NAME unified_inbox_three_owners COMMAND unified_smoke --smoke)
    set_tests_properties(unified_inbox_three_owners PROPERTIES TIMEOUT 15)
endif()
