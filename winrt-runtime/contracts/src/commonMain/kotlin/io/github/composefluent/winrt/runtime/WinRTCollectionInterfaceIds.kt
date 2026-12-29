package io.github.composefluent.winrt.runtime

@InternalWinRTApi
object WinRTCollectionInterfaceIds {
    @get:WinRTGuid("02B51929-C1C4-4A7E-8940-0312B5C18500")
    val iKeyValuePair: Guid = Guid("02B51929-C1C4-4A7E-8940-0312B5C18500")
    @get:WinRTGuid("FAA585EA-6214-4217-AFDA-7F46DE5869B3")
    val iIterable: Guid = Guid("FAA585EA-6214-4217-AFDA-7F46DE5869B3")
    @get:WinRTGuid("6A79E863-4300-459A-9966-CBB660963EE1")
    val iIterator: Guid = Guid("6A79E863-4300-459A-9966-CBB660963EE1")
    @get:WinRTGuid("BBE1FA4C-B0E3-4583-BAEF-1F1B2E483E56")
    val iVectorView: Guid = Guid("BBE1FA4C-B0E3-4583-BAEF-1F1B2E483E56")
    @get:WinRTGuid("913337E9-11A1-4345-A3A2-4E7F956E222D")
    val iVector: Guid = Guid("913337E9-11A1-4345-A3A2-4E7F956E222D")
    @get:WinRTGuid("3C2925FE-8519-45C1-AA79-197B6718C1C1")
    val iMap: Guid = Guid("3C2925FE-8519-45C1-AA79-197B6718C1C1")
    @get:WinRTGuid("E480CE40-A338-4ADA-ADCF-272272E48CB9")
    val iMapView: Guid = Guid("E480CE40-A338-4ADA-ADCF-272272E48CB9")

    fun keyValuePair(
        key: WinRTTypeSignature,
        value: WinRTTypeSignature,
    ): Guid = ParameterizedInterfaceId.createFromSignature(keyValuePairSignature(key, value))

    fun iterable(element: WinRTTypeSignature): Guid =
        ParameterizedInterfaceId.createFromSignature(iterableSignature(element))

    fun iterator(element: WinRTTypeSignature): Guid =
        ParameterizedInterfaceId.createFromSignature(iteratorSignature(element))

    fun vectorView(element: WinRTTypeSignature): Guid =
        ParameterizedInterfaceId.createFromSignature(vectorViewSignature(element))

    fun vector(element: WinRTTypeSignature): Guid =
        ParameterizedInterfaceId.createFromSignature(vectorSignature(element))

    fun map(
        key: WinRTTypeSignature,
        value: WinRTTypeSignature,
    ): Guid = ParameterizedInterfaceId.createFromSignature(mapSignature(key, value))

    fun mapView(
        key: WinRTTypeSignature,
        value: WinRTTypeSignature,
    ): Guid = ParameterizedInterfaceId.createFromSignature(mapViewSignature(key, value))

    fun keyValuePairSignature(
        key: WinRTTypeSignature,
        value: WinRTTypeSignature,
    ): WinRTTypeSignature = WinRTTypeSignature.ParameterizedInterfaceType(iKeyValuePair, listOf(key, value))

    fun iterableSignature(element: WinRTTypeSignature): WinRTTypeSignature =
        WinRTTypeSignature.ParameterizedInterfaceType(iIterable, listOf(element))

    fun iteratorSignature(element: WinRTTypeSignature): WinRTTypeSignature =
        WinRTTypeSignature.ParameterizedInterfaceType(iIterator, listOf(element))

    fun vectorViewSignature(element: WinRTTypeSignature): WinRTTypeSignature =
        WinRTTypeSignature.ParameterizedInterfaceType(iVectorView, listOf(element))

    fun vectorSignature(element: WinRTTypeSignature): WinRTTypeSignature =
        WinRTTypeSignature.ParameterizedInterfaceType(iVector, listOf(element))

    fun mapSignature(
        key: WinRTTypeSignature,
        value: WinRTTypeSignature,
    ): WinRTTypeSignature = WinRTTypeSignature.ParameterizedInterfaceType(iMap, listOf(key, value))

    fun mapViewSignature(
        key: WinRTTypeSignature,
        value: WinRTTypeSignature,
    ): WinRTTypeSignature = WinRTTypeSignature.ParameterizedInterfaceType(iMapView, listOf(key, value))
}
