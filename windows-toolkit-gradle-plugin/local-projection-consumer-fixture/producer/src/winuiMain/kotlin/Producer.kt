package io.github.composefluent.winrt.consumer.producer

import windows.foundation.Uri
import windows.web.http.filters.HttpBaseProtocolFilter

fun createFilter(): HttpBaseProtocolFilter = HttpBaseProtocolFilter()

fun createLocalUri(): Uri = Uri("file:///C:/WinRT/fixture.mp4")
