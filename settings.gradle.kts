pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "ods_editor"
include(":ods-core")
include(":pdf-core")
// PC tests of the app's PDF code (pdf-box/), run against the desktop PDFBox from the Ubuntu
// package libpdfbox2-java; left out on a computer without it
if (file("/usr/share/java/pdfbox2.jar").exists()) include(":pdf-box-test")
include(":app")
