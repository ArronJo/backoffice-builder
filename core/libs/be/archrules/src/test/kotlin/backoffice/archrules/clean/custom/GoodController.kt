package backoffice.archrules.clean.custom

import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

data class Dto(
    val a: String,
)

@RestController
class GoodController {
    @PostMapping("/api/good/list")
    fun list(): Dto = Dto("a")
}
