# cas stories

## The second project

The developer opens a second Kotlin project that shares most of its libraries with the first. The agent calls `read_dependency_sources`. Analysis runs, but only the handful of libraries the first project didn't have are downloaded. The rest are linked from entries the first project's sync already put in the CAS.

## Disk comes back

The developer stopped working on a project two weeks ago. Its views aged out after a day. A day after that, GC found its unique dependencies referenced by no remaining view and deleted them, a couple of hundred per cycle, until they were gone. Libraries other projects still use stayed.
