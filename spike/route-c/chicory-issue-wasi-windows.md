# Draft issue for Chicory (not filed)

For the owner to file at github.com/dylibso/chicory if they choose to.

---

**Title:** WASI `fd_filestat_get`, `path_filestat_get` and `fd_readdir` return ENOTSUP on Windows hosts

**Version:** 1.7.5 (wasi)

**What happens.** A guest that stats a file or lists a directory in a preopened host directory
(`WasiOptions.builder().withDirectory(guest, hostPath)`) gets `ENOTSUP` (58) when the JVM runs on
Windows. wasi-libc's `chdir`, `stat`, `opendir`/`readdir` and anything built on them fail. The same
guest works on Linux and macOS.

**Why.** `WasiPreview1.pathFilestatGet`, `fdFilestatGet` and `fdReaddir` read the attributes with
`Files.readAttributes(path, "unix:*", ...)`. Windows' default file system provider has no `unix`
attribute view, so the call throws `UnsupportedOperationException`, which is mapped to `ENOTSUP`.

**Reproduction.** Any WASI program compiled with wasi-sdk that calls `chdir("/dir")` or `stat()` on
a file in a preopened directory, run on Windows with that directory mapped from the host's default
file system.

**Suggested fix.** Fall back to `BasicFileAttributes` when the `unix` view isn't supported
(`FileSystem.supportedFileAttributeViews()`): file type from `isDirectory`/`isRegularFile`/
`isSymbolicLink`, size, and the three times; `dev`, `ino` and `nlink` as 0, 0 and 1. (We replaced
the three calls this way in our embedding, reaching the descriptor table from the same package:
`ignition-module/server/src/main/java/com/dylibso/chicory/wasi/PortableStat.java` in
ignition-half-life.)
