package io.github.composefluent.winrt.runtime

enum class WinRTAsyncStatus(val abiValue: Int) {
    Started(0),
    Completed(1),
    Canceled(2),
    Error(3);

    companion object {
        fun fromAbi(value: Int): WinRTAsyncStatus =
            entries.getOrNull(value)
                ?: throw WinRTIllegalArgumentException(
                    "Unknown WinRT async status value: $value",
                    KnownHResults.E_INVALIDARG,
                )
    }
}
