package dev.ticbox.companion.api

/** Public troubleshooting codes. Never reuse a number or attach free-form logs. */
enum class TransferStage(val code: String) {
    SIGN_IN("01"), VERIFY("02"), SAVE("03"), BLUETOOTH("04"), SELECT("05"), BOND("06"),
    CONNECT("07"), MODE("08"), INVENTORY("09"), MATCH("10"), CONFIRM("11"), RESUME("12"),
    PREPARE("13"), FINISH("14"),
}

enum class TransferCause(val code: String) {
    UNKNOWN("00"), CANCELLED("01"), TIMEOUT("02"), INTERRUPTED("03"), UNAVAILABLE("04"),
    DENIED("05"), NETWORK("06"), INVALID("07"), STORAGE("08"), EXPIRED("09"),
    EXISTING_PAIRING("10"), NOT_MIGRATING("11"), OLD_NODE_MISSING("12"), SAME_NODE("13"),
    PEER_CHANGED("14"), NO_ACCOUNT("15"), MULTIPLE_ACCOUNTS("16"), MISMATCH("17"),
    MALFORMED_REPLY("18"), WATCH_REJECTED("19"), WATCH_CANCELLED("20"), DISCONNECTED("21"),
    ASSOCIATION_ENDED("22"), NOT_READY("23"), UNSUPPORTED("24"), NO_CREDENTIAL("25"),
    PROVIDER("26"), BUSY("27"), TRANSPORT("28"), PROTOCOL("29"), BLUETOOTH_OFF("30"),
    SELECTION("31"), BOND_FAILED("32"),
}

data class TransferProblem(val stage: TransferStage, val cause: TransferCause) {
    val code: String get() = "T${stage.code}-${cause.code}"
}
