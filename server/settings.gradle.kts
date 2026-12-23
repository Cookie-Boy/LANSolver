rootProject.name = "lansolver-server"

include(":numerical-core")
project(":numerical-core").projectDir = file("../numerical-core")

include(":worker")
project(":worker").projectDir = file("../worker")
