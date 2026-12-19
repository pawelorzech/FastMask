package com.fastmask.debug

import com.fastmask.data.demo.demoMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.EmailState.DELETED
import com.fastmask.domain.model.EmailState.DISABLED
import com.fastmask.domain.model.EmailState.ENABLED
import com.fastmask.domain.model.EmailState.PENDING
import com.fastmask.domain.model.MaskedEmail
import java.time.Duration
import java.time.Instant

/** Debug-only fixture sets for the break-UI pass (emil-break-ui). Switched by [FixtureReceiver]. */
enum class DemoFixture { DEMO, WORST, EMPTY, ONE, TWO, FIVE, TWENTY_TWO, THOUSAND }

private const val LONG_NOTE =
    "Newsletter i promocje sklepu z elektroniką użytkową: Black Friday, Cyber Monday, zwroty, " +
        "serwis gwarancyjny i faktury za zamówienia firmowe. Ten adres podajemy tylko im, " +
        "więc jeśli coś stąd przyjdzie od kogoś innego, to wyciek."

fun worstCaseMasks(now: Instant): List<MaskedEmail> {
    fun m(
        id: String,
        email: String,
        state: EmailState = ENABLED,
        domain: String? = null,
        note: String? = null,
        by: String? = "Fastmail",
        url: String? = null,
        created: Instant? = now.minus(Duration.ofDays(40)),
        last: Instant? = null,
    ) = MaskedEmail(
        id,
        email,
        state,
        domain,
        note,
        by,
        url,
        email.substringBefore('@').substringBeforeLast('.'),
        created,
        last,
    )

    val longA = "aleksandra_wisniewska_kowalczyk_newsletter_2026_listopad_wyprzed.k3fz@fastmail.com"
    val longB = "bartholomew_fitzgerald_northwind_industries_holdings_billing.q9xd@fastmail.com"
    return listOf(
        m(
            "w01",
            longA,
            ENABLED,
            "https://www.konstantynopolitanczykowianeczka-sklep.example.com",
            LONG_NOTE,
            "Bitwarden Browser Extension (Firefox, Linux) 2026.11.1",
            "https://www.konstantynopolitanczykowianeczka-sklep.example.com/konto/ustawienia/powiadomienia?utm_source=newsletter",
            last = now.minusSeconds(180),
        ),
        m("w02", "quiet.harbor942@fastmail.com", PENDING, created = now.minusSeconds(7_200)),
        m(
            "w03",
            longB,
            DISABLED,
            "https://billing.northwind-industries-holdings.example.com",
            "Faktury, dział księgowości, oddział w Gdańsku",
            last = now.minus(Duration.ofDays(9)),
        ),
        m(
            "w04",
            longA.replace("k3fz", "k3fa"),
            DELETED,
            "https://zazolc-gesla-jazn.example",
            "Stary sklep (zamknięty)",
            last = now.minus(Duration.ofDays(400)),
        ),
        m("w05", "a.k3fz@fastmail.com", ENABLED, "https://a.example", "A", last = now.minusSeconds(40)),
        m(
            "w06",
            "calm.river078@fastmail.com",
            ENABLED,
            "https://amazon.pl",
            "🦊 Fox: sklep z pamiątkami",
            last = now.minus(Duration.ofHours(5)),
        ),
        m("w07", "blue.morning315@fastmail.com", ENABLED, "   ", "   ", last = now.minus(Duration.ofDays(2))),
        m("w08", "swift.cloud447@fastmail.com", ENABLED, "https://stripe.com", "Stripe", created = null, last = null),
        m(
            "w09",
            "warm.silk862@fastmail.com",
            ENABLED,
            "https://allegro.pl",
            "Allegro",
            last = now.plus(Duration.ofDays(3)),
        ),
        m(
            "w10",
            longB.replace("q9xd", "q9xe"),
            PENDING,
            "https://billing.northwind-industries-holdings.example.com",
            created = now.minusSeconds(30),
        ),
        m(
            "w11",
            "gentle.bridge501@fastmail.com",
            DISABLED,
            "https://vercel.com",
            "Newsletter",
            last = now.minus(Duration.ofDays(430)),
        ),
        m(
            "w12",
            "bright.echo284@fastmail.com",
            DELETED,
            "https://github.com",
            "<b>GitHub</b> & \"Co\" **bold**",
            last = now.minus(Duration.ofDays(70)),
        ),
        m(
            "w13",
            "clever.path619@fastmail.com",
            ENABLED,
            "https://substack.com",
            "Newsletter",
            last = now.minus(Duration.ofDays(5)),
        ),
    )
}

fun fixtureMasks(
    fixture: DemoFixture,
    now: Instant,
): List<MaskedEmail> =
    when (fixture) {
        DemoFixture.DEMO -> demoMasks(now)
        DemoFixture.WORST -> worstCaseMasks(now)
        DemoFixture.EMPTY -> emptyList()
        DemoFixture.ONE -> worstCaseMasks(now).take(1)
        DemoFixture.TWO -> worstCaseMasks(now).take(2)
        DemoFixture.FIVE -> worstCaseMasks(now).take(5)
        DemoFixture.TWENTY_TWO -> generated(22, now)
        DemoFixture.THOUSAND -> generated(1000, now)
    }

private fun generated(
    n: Int,
    now: Instant,
): List<MaskedEmail> {
    val base = worstCaseMasks(now)
    return List(n) { i ->
        val b = base[i % base.size]
        b.copy(
            id = "g%04d".format(i),
            email = b.email.replace("@", "$i@"),
            lastMessageAt = now.minusSeconds(60L * i * 7),
        )
    }
}
