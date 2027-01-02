package base

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

/** The expected values are what Python 3.14 answers with TZ=America/Los_Angeles. */
class ClockTest {
    private var was: String? = null

    @Before
    fun setUp() {
        was = os.environ["TZ"]
        zone("America/Los_Angeles")
    }

    @After
    fun tearDown() = zone(was)

    private fun zone(name: String?) {
        if (name == null) os.environ.remove("TZ") else os.environ["TZ"] = name
        time.tzset()
    }

    @Test
    fun the_time_of_a_place() {
        val cases =
            listOf(
                Triple(0.0, listOf(1969, 12, 31, 16, 0, 0, 2, 365, 0), "1969-12-31 16:00:00 Wed Dec 365 -0800 PST"),
                Triple(1_700_000_000.75, listOf(2023, 11, 14, 14, 13, 20, 1, 318, 0), "2023-11-14 14:13:20 Tue Nov 318 -0800 PST"),
                Triple(1_772_964_000.0, listOf(2026, 3, 8, 3, 0, 0, 6, 67, 1), "2026-03-08 03:00:00 Sun Mar 067 -0700 PDT"),
                Triple(-1.0, listOf(1969, 12, 31, 15, 59, 59, 2, 365, 0), "1969-12-31 15:59:59 Wed Dec 365 -0800 PST"),
            )
        for ((at, tuple, text) in cases) {
            assertEquals(tuple, time.localtime(at).toList())
            assertEquals(text, time.strftime("%Y-%m-%d %H:%M:%S %a %b %j %z %Z", time.localtime(at)))
        }
        assertEquals(1_772_965_800.0, time.mktime(listOf(2026, 3, 8, 2, 30, 0, 0, 0, -1)), 0.0)
        assertEquals(1_793_525_400.0, time.mktime(listOf(2026, 11, 1, 1, 30, 0, 0, 0, 0)), 0.0)
        assertEquals(1_798_790_400.0, time.mktime(listOf(2026, 13, 1, 0, 0, 0, 0, 0, -1)), 0.0)
        assertEquals(1_767_265_200.0, time.mktime(time.strptime("20260101030000", "%Y%m%d%H%M%S")), 0.0)
        assertEquals(listOf(2026, 2, 3, 0, 0, 0, 1, 34, -1), time.strptime("2026-2-3", "%Y-%m-%d").toList())
        assertEquals("unconverted data remains: 0", assertThrows(ValueError::class.java) { time.strptime("20261301000000", "%Y%m%d%H%M%S") }.message)
        assertEquals("day 30 must be in range 1..28 for month 2 in year 2026", assertThrows(ValueError::class.java) { time.strptime("20260230000000", "%Y%m%d%H%M%S") }.message)
        assertEquals(listOf(1980, 1, 1), time.gmtime(315_532_800.0).cut(0, 3))
        zone("JST-9")
        assertEquals("09:00 +0900 JST", time.strftime("%H:%M %z %Z", time.localtime(0.0)))
    }

    @Test
    fun datetimes() {
        val cases =
            listOf(
                Triple(datetime.datetime(2026, 3, 8, 2, 30), 1_772_965_800.0, "2026-03-08T04:30:00"),
                Triple(datetime.datetime(2026, 11, 1, 1, 30), 1_793_521_800.0, "2026-11-01T01:30:00"),
                Triple(datetime.datetime(2026, 6, 1, 3, 0), 1_780_308_000.0, "2026-06-01T04:00:00"),
            )
        for ((d, stamp, later) in cases) {
            assertEquals(stamp, d.timestamp(), 0.0)
            assertEquals(later, datetime.fromtimestamp(stamp + 3600).isoformat())
        }
        val d = datetime.fromtimestamp(1_793_526_000.5)
        assertEquals("2026-11-01 01:40:00.500000", str(d))
        assertEquals(1_793_531_700.0, d.replace(hour = 3, minute = 15, second = 0, microsecond = 0).timestamp(), 0.0)
        assertEquals("2026-10-31 01:40", (d - timedelta(days = 1)).isoformat(" ", "minutes"))
        assertEquals(6, d.weekday())
        val x = datetime.datetime.fromtimestamp(1_800_000_000.123456, zoneinfo.ZoneInfo("Europe/Paris"))
        assertEquals("2027-01-15 09:00:00.123456+01:00", str(x))
        assertEquals(3600.0, x.utcoffset()!!.totalSeconds(), 0.0)
        assertEquals("2027-01-15", x.date().isoformat())
        assertEquals("2027 +0100 CET 123456", x.strftime("%Y %z %Z %f"))
        assertEquals("2027-01-15 02:30:00-05:30", str(datetime.datetime.fromtimestamp(1_800_000_000, timezone(timedelta(minutes = -330)))))
        val iso =
            listOf(
                Triple("2026-12-01T10:20:30Z", "2026-12-01 10:20:30+00:00", 1_796_120_430.0), Triple("2026-12-01 10:20", "2026-12-01 10:20:00", 1_796_149_200.0),
                Triple("2026-12-01", "2026-12-01 00:00:00", 1_796_112_000.0), Triple("20261201T102030.5-0330", "2026-12-01 10:20:30.500000-03:30", 1_796_133_030.5),
            )
        for ((text, shown, stamp) in iso) datetime.fromisoformat(text).let { assertEquals(shown, str(it)); assertEquals(stamp, it.timestamp(), 0.0) }
        assertThrows(ValueError::class.java) { datetime.fromisoformat("nonsense") }
        assertEquals("-1 day, 0:00:05", str(timedelta(days = -1, seconds = 5)))
        assertEquals(5400.0, timedelta(hours = 1.5).totalSeconds(), 0.0)
        assertEquals(365, (datetime.date.fromisoformat("2026-03-01") - datetime.date.fromisoformat("2025-03-01")).days)
        assertEquals(timedelta(hours = 2), timezone(timedelta(minutes = 120)).utcoffset(null))
        assertThrows(ZoneInfoNotFoundError::class.java) { zoneinfo.ZoneInfo("Mars/Olympus") }
    }

    @Test
    fun the_dates_of_mail() {
        val cases =
            listOf(
                Triple("Mon, 30 Nov 2026 12:34:56 +0100", "2026-11-30 12:34:56+01:00", 1_796_038_496.0),
                Triple("Mon, 30 Nov 2026 12:34:56 GMT", "2026-11-30 12:34:56+00:00", 1_796_042_096.0),
                Triple("30 Nov 2026 12:34:56", "2026-11-30 12:34:56", 1_796_070_896.0),
                Triple("Monday, 30-Nov-26 12:34:56 EST", "2026-11-30 12:34:56-05:00", 1_796_060_096.0),
                Triple("Mon Nov 30 12:34:56 2026", "2026-11-30 12:34:56", 1_796_070_896.0),
                Triple("Mon, 30 Nov 2026 12:34 -0000", "2026-11-30 12:34:00", 1_796_070_840.0),
            )
        for ((text, shown, stamp) in cases) parsedateToDatetime(text).let { assertEquals(text, shown, str(it)); assertEquals(stamp, it.timestamp(), 0.0) }
        for (bad in listOf("x", "", "32 Nov 2026 12:00:00 +0000", "Mon, 30 Nov 2026 12:34:56 +9900")) assertThrows(bad, ValueError::class.java) { parsedateToDatetime(bad) }
    }

    @Test
    fun clocks_go_on() {
        val a = time.monotonic()
        time.sleep(0.01)
        assertEquals(true, time.monotonic() - a >= 0.009 && time.time() > 1.7e9)
        assertThrows(ValueError::class.java) { time.sleep(-1) }
    }
}
