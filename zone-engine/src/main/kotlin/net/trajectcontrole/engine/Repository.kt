package net.trajectcontrole.engine

/** The app's repository on GitHub. After renaming it, change [NAME] here and GITHUB_REPO in the zone editor. */
object Repository {
    const val NAME = "woutdekeyser-star/osmand-average-speed-zone"
    const val URL = "https://github.com/$NAME"

    /** The newest built-in zone list, as on the main branch. */
    const val ZONE_LIST_URL = "https://raw.githubusercontent.com/$NAME/main/app/src/main/assets/builtin-zones.csv"
}
