package backoffice.server.config

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions

/**
 * 소유자만 쓰는 파일 · 폴더 권한 — 만들 때 넘기는 속성.
 * POSIX 권한이 없는 파일 시스템(Windows)에서는 속성을 넘기면 만들기 자체가 실패하므로 빈 값을 준다 — 그곳은 폴더의 접근 권한(ACL)에 맡긴다
 */
object OwnerOnly {
    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    /** 폴더 — rwx------ */
    val DIR: Array<FileAttribute<*>> = of("rwx------")

    /** 파일 — rw------- */
    val FILE: Array<FileAttribute<*>> = of("rw-------")

    /**
     * 이미 있는 폴더 · 파일을 소유자 전용으로 바꾼다 — 기동 umask 와 관계없이 다른 OS 계정이 읽지 못하게.
     * 폴더는 700, 그 안의 일반 파일은 600. 심볼릭 링크는 따라가지 않는다
     */
    fun restrict(dir: Path) {
        if (!posix || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
        Files.list(dir).use { files ->
            files.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.forEach {
                Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
            }
        }
    }

    private fun of(mode: String): Array<FileAttribute<*>> = if (posix) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode))) else emptyArray()
}
