/** The launcher with settings of its own, for its tests where there is no Java (`try_launcher.py`): what `python -c` is told in Python's. No part of the image. */
package tried

import base.*
import launcher.launcher

fun main(args: Array<String>) = sys.main(args) {
    if (!sys.argv[1].startsWith("{")) {
        sys.exit(launcher.main(sys.argv.cut(1))) // it starts itself to fetch something; and as it is started in the image
    }
    val d = json.loads(sys.argv[1]) as Map<*, *>
    fun seconds(name: String, otherwise: Double) = (d[name] as Number?)?.toDouble() ?: otherwise
    sys.exit(
        launcher.Launcher(
            launcher.Settings(
                uid = int(d["uid"]), gid = int(d["gid"]), args = (d["args"] as List<*>).map { it as String }, image = d["image"] as String,
                app = Path(d["app"] as String), code = Path(d["code"] as String), keys = Path(d["keys"] as String), releases = d["releases"] as String,
                program = d["program"] as String, answerSeconds = seconds("answer_seconds", 600.0), settleSeconds = seconds("settle_seconds", 120.0),
                stopSeconds = seconds("stop_seconds", 7.5),
            ),
        ).run(),
    )
}
