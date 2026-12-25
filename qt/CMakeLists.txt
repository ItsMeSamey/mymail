cmake_minimum_required(VERSION 3.21)
project(BetterMail VERSION 0.1.0 LANGUAGES CXX)
find_package(Qt6 6.3 REQUIRED COMPONENTS Widgets PrintSupport)
find_program(CARGO cargo REQUIRED)
qt_add_executable(BetterMail WIN32 main.cpp)
set(launcher "${CMAKE_CURRENT_SOURCE_DIR}/../android/artwork/launcher-mark.svg")
set_source_files_properties("${launcher}" PROPERTIES QT_RESOURCE_ALIAS launcher.svg)
qt_add_resources(BetterMail launcher PREFIX / FILES "${launcher}")
target_link_libraries(BetterMail PRIVATE Qt6::Widgets Qt6::PrintSupport)
if(UNIX AND NOT APPLE)
    find_package(KF6Wallet QUIET)
    if(TARGET KF6::Wallet)
        target_link_libraries(BetterMail PRIVATE KF6::Wallet)
        target_compile_definitions(BetterMail PRIVATE HAVE_KWALLET)
    endif()
    find_package(KF6ColorScheme REQUIRED)
    target_link_libraries(BetterMail PRIVATE KF6::ColorScheme)
    target_compile_definitions(BetterMail PRIVATE HAVE_KCOLORSCHEME)
endif()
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
