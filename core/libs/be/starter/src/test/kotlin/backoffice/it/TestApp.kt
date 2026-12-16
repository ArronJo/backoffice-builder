package backoffice.it

import backoffice.pii.Pii
import backoffice.pii.PiiType
import backoffice.server.auth.MinRole
import backoffice.server.business.Business
import backoffice.server.pii.PiiConverters
import backoffice.server.pii.PiiScreen
import backoffice.server.web.BackofficeApi
import backoffice.server.web.Menu
import backoffice.server.web.MenuCatalog
import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

/** 시험용 업무 — 빌더가 만드는 코드와 같은 모양 */
@SpringBootApplication
class TestApp

@Entity
@Table(name = "thing")
class Thing(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) @Column(columnDefinition = "INTEGER") var id: Long? = null,
    @Column(nullable = false, unique = true) var number: String = "",
    @Pii(PiiType.RRN) @Convert(converter = PiiConverters.Rrn::class) @Column(name = "rrn", columnDefinition = "BLOB") var rrn: String? = null,
    @Column(name = "memo") var memo: String? = null,
)

interface ThingRepository : JpaRepository<Thing, Long> {
    fun findByNumber(number: String): Thing?
}

data class ThingRow(
    val number: String,
    @Pii(PiiType.RRN) val rrn: String?,
    val memo: String?,
)

data class ThingCreate(
    @Pii(PiiType.RRN) val rrn: String? = null,
    val memo: String? = null,
)

data class ThingKey(
    val number: String = "",
)

data class ThingSearch(
    val page: Int = 1,
)

@RestController
class ThingController(
    private val repo: ThingRepository,
    private val numbers: backoffice.server.business.BusinessNumbers,
) {
    @BackofficeApi(minRole = [MinRole.USER])
    @PiiScreen("thing")
    @PostMapping("/api/thing/list")
    fun list(
        @RequestBody s: ThingSearch,
    ): List<ThingRow> = repo.findAll().drop((s.page - 1) * 1000).map { ThingRow(it.number, it.rrn, it.memo) }

    @BackofficeApi(minRole = [MinRole.OWNER])
    @PostMapping("/api/thing/create")
    fun create(
        @RequestBody c: ThingCreate,
    ): ThingRow {
        Business.check("주민등록번호", c.rrn, required = true, maxLength = 0, type = Business.Type.STRING)
        val t = repo.save(Thing(number = numbers.next("THG", "thing"), rrn = c.rrn, memo = c.memo))
        return ThingRow(t.number, t.rrn, t.memo)
    }

    @BackofficeApi(minRole = [MinRole.USER], approval = "thing.delete")
    @PostMapping("/api/thing/delete")
    fun delete(
        @RequestBody k: ThingKey,
    ): ThingKey {
        repo.delete(repo.findByNumber(k.number) ?: Business.notFound())
        return k
    }
}

@Component
class TestMenus : MenuCatalog {
    override fun menus() =
        listOf(
            Menu(
                "thing",
                "물건",
                10,
                mapOf("list" to Menu.Feature(MinRole.USER, false), "create" to Menu.Feature(MinRole.OWNER, false), "delete" to Menu.Feature(MinRole.USER, true)),
            ),
        )
}
