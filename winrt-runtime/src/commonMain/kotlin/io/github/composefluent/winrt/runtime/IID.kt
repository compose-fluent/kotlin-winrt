package io.github.composefluent.winrt.runtime

object IID {
    val IUnknown: Guid = guidOf("00000000-0000-0000-C000-000000000046")
    val IInspectable: Guid = guidOf("AF86E2E0-B12D-4C6A-9C5A-D7AA65101E90")
    val IWeakReference: Guid = guidOf("00000037-0000-0000-C000-000000000046")
    val IWeakReferenceSource: Guid = guidOf("00000038-0000-0000-C000-000000000046")
    val IReferenceTracker: Guid = guidOf("11D3B13A-180E-4789-A8BE-7712882893E6")
    val IReferenceTrackerTarget: Guid = guidOf("64BD43F8-BFEE-4EC4-B7EB-2935158DAE21")
    val IReferenceTrackerExtension: Guid = guidOf("4E897CAA-59D5-4613-8F8C-F7EBD1F399B0")
    val IReferenceTrackerManager: Guid = guidOf("3CF184B4-7CCB-4DDA-8455-7E6CE99A3298")
    val IReferenceTrackerHost: Guid = guidOf("29A71C6A-3C42-4416-A39D-E2825A07A773")
    val IFindReferenceTargetsCallback: Guid = guidOf("04B3486C-4687-4229-8D14-505AB584DD88")
    val IActivationFactory: Guid = guidOf("00000035-0000-0000-C000-000000000046")
    val IAgileObject: Guid = guidOf("94EA2B94-E9CC-49E0-C0FF-EE64CA8F5B90")
    val IAgileReference: Guid = guidOf("C03F6A43-65A4-9818-987E-E0B810D2A6F2")
    val IMarshal: Guid = guidOf("00000003-0000-0000-C000-000000000046")
    val IBuffer: Guid get() = BufferIids.IBuffer
    val IBufferByteAccess: Guid get() = BufferIids.IBufferByteAccess
    val IMemoryBufferByteAccess: Guid get() = BufferIids.IMemoryBufferByteAccess
    val IContextCallback: Guid = guidOf("000001DA-0000-0000-C000-000000000046")
    val ICallbackWithNoReentrancyToApplicationSTA: Guid = guidOf("0A299774-3E4E-FC42-1D9D-72CEE105CA57")
    val IErrorInfo: Guid = guidOf("1CF2B120-547D-101B-8E65-08002B2BD119")
    val ISupportErrorInfo: Guid = guidOf("DF0B3D60-548F-101B-8E65-08002B2BD119")
    val ILanguageExceptionErrorInfo: Guid = guidOf("04A2DBF3-DF83-116C-0946-0812ABF6E07D")
    val ILanguageExceptionErrorInfo2: Guid = guidOf("5746E5C4-5B97-424C-B620-2822915734DD")
    val IRestrictedErrorInfo: Guid = guidOf("82BA7092-4C88-427D-A7BC-16DD93FEB67E")
    val MUX_INotifyPropertyChanged: Guid = guidOf("90B17601-B065-586E-83D9-9ADC3A695284")
    val WUX_INotifyPropertyChanged: Guid = guidOf("CF75D69C-F2F4-486B-B302-BB4C09BAEBFA")
    val MUX_INotifyCollectionChanged: Guid = guidOf("530155E1-28A5-5693-87CE-30724D95A06D")
    val WUX_INotifyCollectionChanged: Guid = guidOf("28B167D5-1A31-465B-9B25-D5C3AE686C40")
    val MUX_INotifyCollectionChangedEventArgsFactory: Guid get() = EventArgsFactoryIids.MUX_INotifyCollectionChangedEventArgsFactory
    val WUX_INotifyCollectionChangedEventArgsFactory: Guid get() = EventArgsFactoryIids.WUX_INotifyCollectionChangedEventArgsFactory
    val MUX_INotifyCollectionChangedEventArgs: Guid = guidOf("DA049FF2-D2E0-5FE8-8C7B-F87F26060B6F")
    val WUX_INotifyCollectionChangedEventArgs: Guid = guidOf("4CF68D33-E3F2-4964-B85E-945B4F7E2F21")
    val MUX_NotifyCollectionChangedEventHandler: Guid = guidOf("8B0909DC-2005-5D93-BF8A-725F017BAA8D")
    val WUX_NotifyCollectionChangedEventHandler: Guid = guidOf("CA10B37C-F382-4591-8557-5E24965279B0")
    val MUX_PropertyChangedEventArgsRuntimeClassFactory: Guid get() = EventArgsFactoryIids.MUX_PropertyChangedEventArgsRuntimeClassFactory
    val WUX_PropertyChangedEventArgsRuntimeClassFactory: Guid get() = EventArgsFactoryIids.WUX_PropertyChangedEventArgsRuntimeClassFactory
    val MUX_PropertyChangedEventHandler: Guid = guidOf("E3DE52F6-1E32-5DA6-BB2D-B5B6096C962D")
    val WUX_PropertyChangedEventHandler: Guid = guidOf("50F19C16-0A22-4D8E-A089-1EA9951657D2")
    val DataErrorsChangedEventArgsRuntimeClassFactory: Guid get() = EventArgsFactoryIids.DataErrorsChangedEventArgsRuntimeClassFactory
    val UriRuntimeClassFactory: Guid = guidOf("44A9796F-723E-4FDF-A218-033E75B0C084")
    val INotifyDataErrorInfo: Guid = guidOf("0EE6C2CC-273E-567D-BC0A-1DD87EE51EBA")
    val ICommand: Guid = guidOf("E5AF3542-CA67-4081-995B-709DD13792DF")
    val IGlobalInterfaceTable: Guid = guidOf("00000146-0000-0000-C000-000000000046")
    // Definition IIDs are also required as compile-time annotation arguments.
    const val EVENT_HANDLER_GENERIC = WinRTEventInterfaceIds.EVENT_HANDLER_GENERIC
    const val TYPED_EVENT_HANDLER_GENERIC = WinRTEventInterfaceIds.TYPED_EVENT_HANDLER_GENERIC
    /** The closed Windows.Foundation.EventHandler<Object> IID used by ICommand. */
    val EventHandler: Guid = guidOf(WinRTEventInterfaceIds.EVENT_HANDLER)
    val DispatcherQueueHandler: Guid = guidOf("2E0872A9-4E29-5F14-B688-FB96D5F9D5F8")
    val IReference: Guid = guidOf("61C17706-2D65-11E0-9AE8-D48564015472")
    val IBindableVectorView: Guid = guidOf("346DD6E7-976E-4BC3-815D-ECE243BC0F33")
    val IEnumerable: Guid = guidOf("036D2C08-DF29-41AF-8AA2-D774BE62BA6F")
    val IList: Guid = guidOf("393DE7DE-6FD0-4C0D-BB71-47244A113E93")
    val ICustomProperty: Guid = guidOf("30DA92C0-23E8-42A0-AE7C-734A0E5D2782")
    val ICustomPropertyProvider: Guid = guidOf("7C925755-3E48-42B4-8677-76372267033F")
    val IPropertyValue: Guid = guidOf("4BD682DD-7554-40E9-9A9B-82654EDE7E62")
    val IDisposable: Guid = guidOf("30D5A829-7FA4-4026-83BB-D75BAE4EA99E")
    val IStringable: Guid = guidOf("96369F54-8EB6-48F0-ABCE-C1B211E627C3")
    val IServiceProvider: Guid = guidOf("68B3A2DF-8173-539F-B524-C8A2348F5AFB")
    val IReferenceOfPoint: Guid = guidOf("84F14C22-A00A-5272-8D3D-82112E66DF00")
    val IReferenceOfSize: Guid = guidOf("61723086-8E53-5276-9F36-2A4BB93E2B75")
    val IReferenceOfRect: Guid = guidOf("80423F11-054F-5EAC-AFD3-63B6CE15E77B")
    val IReferenceMatrix3x2: Guid = guidOf("76358CFD-2CBD-525B-A49E-90EE18247B71")
    val IReferenceMatrix4x4: Guid = guidOf("DACBFFDC-68EF-5FD0-B657-782D0AC9807E")
    val IReferencePlane: Guid = guidOf("46D542A1-52F7-58E7-ACFC-9A6D364DA022")
    val IReferenceQuaternion: Guid = guidOf("B27004BB-C014-5DCE-9A21-799C5A3C1461")
    val IReferenceVector2: Guid = guidOf("48F6A69E-8465-57AE-9400-9764087F65AD")
    val IReferenceVector3: Guid = guidOf("1EE770FF-C954-59CA-A754-6199A9BE282C")
    val IReferenceVector4: Guid = guidOf("A5E843C9-ED20-5339-8F8D-9FE404CF3654")
    val IReferenceArrayOfInt32: Guid = guidOf("A6D080A5-B087-5BC2-9A9F-5CD687B4D1F7")
    val IReferenceArrayOfString: Guid = guidOf("0385688E-E3C7-5C5E-A389-5524EDE349F1")
    val IReferenceArrayOfByte: Guid = guidOf("2AF22683-3734-56D0-A60E-688CC85D1619")
    val IReferenceArrayOfSByte: Guid = guidOf("08DE13EA-BBBF-50DB-A403-578420BB49EF")
    val IReferenceArrayOfInt16: Guid = guidOf("912F8FD7-ADC0-5D60-A896-7ED76089CC5B")
    val IReferenceArrayOfUInt16: Guid = guidOf("6624A2DD-83F7-519C-9D55-BB1F6560456B")
    val IReferenceArrayOfUInt32: Guid = guidOf("97374B68-EB87-56CC-B18E-27EF0F9CFC0C")
    val IReferenceArrayOfInt64: Guid = guidOf("6E333271-2E2A-5955-8790-836C76EE53B6")
    val IReferenceArrayOfUInt64: Guid = guidOf("38B60434-D67C-523E-9D0E-24D643411073")
    val IReferenceArrayOfSingle: Guid = guidOf("6AB1EA83-CB41-5F99-92CC-23BD4336A1FB")
    val IReferenceArrayOfDouble: Guid = guidOf("D301F253-E0A3-5D2B-9A41-A4D62BEC4623")
    val IReferenceArrayOfChar: Guid = guidOf("A4095AAB-EB7D-5782-8FAD-1609DEA249AD")
    val IReferenceArrayOfBoolean: Guid = guidOf("E8E72666-48CC-593F-BA85-2663496956E3")
    val IReferenceArrayOfGuid: Guid = guidOf("EECF9838-C1C2-5B4A-976F-CEC261AE1D55")
    val IReferenceArrayOfDateTimeOffset: Guid = guidOf("1B8E9594-588E-5A07-9E65-0731A4C9A2DB")
    val IReferenceArrayOfTimeSpan: Guid = guidOf("AD73197D-2CFA-57A6-8993-9FAC40FEB791")
    val IReferenceArrayOfObject: Guid = guidOf("9CD7A84F-0C80-59C5-B44E-977841BB43D9")
    val IReferenceArrayOfType: Guid = guidOf("DA8457A7-C2EB-5DA1-80BE-7132A2E1BFA4")
    val IReferenceArrayOfPoint: Guid = guidOf("39313214-5C7D-599D-AE5A-17D9D6492258")
    val IReferenceArrayOfSize: Guid = guidOf("3B40E9D4-E0C3-56F6-B88B-E505EB73757B")
    val IReferenceArrayOfRect: Guid = guidOf("8A444256-D661-5E9A-A72B-D8F1D7962D0C")
    val IReferenceArrayOfMatrix3x2: Guid = guidOf("A525D9FF-C09B-501A-A785-4D1ED9E102B8")
    val IReferenceArrayOfMatrix4x4: Guid = guidOf("FC0D5A15-8F9D-5E8F-8828-AEF2C2E25BAD")
    val IReferenceArrayOfPlane: Guid = guidOf("F9CF7F7D-5459-5F98-91B9-F2632A9EC298")
    val IReferenceArrayOfQuaternion: Guid = guidOf("E9BA76BE-2C31-5E1D-98A4-EBDB625AEE93")
    val IReferenceArrayOfVector2: Guid = guidOf("29DF2178-FFDB-563E-88DB-3869A007305E")
    val IReferenceArrayOfVector3: Guid = guidOf("AA1A35FA-0B4E-5248-BD79-FFD47CFE4027")
    val IReferenceArrayOfVector4: Guid = guidOf("68757250-5849-5772-90E3-AADB4C970BFF")
    val IReferenceArrayOfException: Guid = guidOf("401AE4CC-4AB9-5A8F-B993-E327900C364D")
    val NullableByte: Guid = guidOf("E5198CC8-2873-55F5-B0A1-84FF9E4AAD62")
    val NullableSByte: Guid = guidOf("95500129-FBF6-5AFC-89DF-70642D741990")
    val NullableShort: Guid = guidOf("6EC9E41B-6709-5647-9918-A1270110FC4E")
    val NullableUShort: Guid = guidOf("5AB7D2C3-6B62-5E71-A4B6-2D49C4F238FD")
    val NullableInt: Guid = guidOf("548CEFBD-BC8A-5FA0-8DF2-957440FC8BF4")
    val NullableUInt: Guid = guidOf("513EF3AF-E784-5325-A91E-97C2B8111CF3")
    val NullableLong: Guid = guidOf("4DDA9E24-E69F-5C6A-A0A6-93427365AF2A")
    val NullableULong: Guid = guidOf("6755E376-53BB-568B-A11D-17239868309E")
    val NullableFloat: Guid = guidOf("719CC2BA-3E76-5DEF-9F1A-38D85A145EA8")
    val NullableDouble: Guid = guidOf("2F2D6C29-5473-5F3E-92E7-96572BB990E2")
    val NullableChar: Guid = guidOf("FB393EF3-BBAC-5BD5-9144-84F23576F415")
    val NullableBool: Guid = guidOf("3C00FD60-2950-5939-A21A-2D12C5A01B8A")
    val NullableGuid: Guid = guidOf("7D50F649-632C-51F9-849A-EE49428933EA")
    val NullableDateTimeOffset: Guid = guidOf("5541D8A7-497C-5AA4-86FC-7713ADBF2A2C")
    val NullableTimeSpan: Guid = guidOf("604D0C4C-91DE-5C2A-935F-362F13EAF800")
    val NullableObject: Guid = guidOf("06DCCC90-A058-5C88-87B7-6F3360A2FC16")
    val NullableType: Guid = guidOf("3830AD99-D8DA-53F3-989B-FC92AD222778")
    val NullableException: Guid = guidOf("6FF27A1E-4B6A-59B7-B2C3-D1F2EE474593")
    val NullableEventHandler: Guid get() = NullableEventHandlerIids.NullableEventHandler
    val NullableString: Guid = guidOf("FD416DFB-2A07-52EB-AAE3-DFCE14116C05")
    val MUX_NullablePropertyChangedEventHandler: Guid get() = NullableEventHandlerIids.MUX_NullablePropertyChangedEventHandler
    val WUX_NullablePropertyChangedEventHandler: Guid get() = NullableEventHandlerIids.WUX_NullablePropertyChangedEventHandler
    val MUX_NullableNotifyCollectionChangedEventHandler: Guid get() = NullableEventHandlerIids.MUX_NullableNotifyCollectionChangedEventHandler
    val WUX_NullableNotifyCollectionChangedEventHandler: Guid get() = NullableEventHandlerIids.WUX_NullableNotifyCollectionChangedEventHandler
}

// Keep optional SDK groups out of the shared IUnknown/activation initialization path.
// A group is initialized once on first access and can be removed as a unit by DCE.
private object BufferIids {
    val IBuffer: Guid = guidOf("905A0FE0-BC53-11DF-8C49-001E4FC686DA")
    val IBufferByteAccess: Guid = guidOf("905A0FEF-BC53-11DF-8C49-001E4FC686DA")
    val IMemoryBufferByteAccess: Guid = guidOf("5B0D3235-4DBA-4D44-865E-8F1D0E4FD04D")
}

private object EventArgsFactoryIids {
    val MUX_INotifyCollectionChangedEventArgsFactory: Guid = guidOf("5108EBA4-4892-5A20-8374-A96815E0FD27")
    val WUX_INotifyCollectionChangedEventArgsFactory: Guid = guidOf("B30C3E3A-DF8D-44A5-9A38-7AC0D08CE63D")
    val MUX_PropertyChangedEventArgsRuntimeClassFactory: Guid = guidOf("7C0C27A8-0B41-5070-B160-FC9AE960A36C")
    val WUX_PropertyChangedEventArgsRuntimeClassFactory: Guid = guidOf("6DCC9C03-E0C7-4EEE-8EA9-37E3406EEB1C")
    val DataErrorsChangedEventArgsRuntimeClassFactory: Guid = guidOf("62D0BD1E-B85F-5FCC-842A-7CB0DDA37FE5")
}

private object NullableEventHandlerIids {
    val NullableEventHandler: Guid = guidOf("25230F05-B49C-57EE-8961-5373D98E1AB1")
    val MUX_NullablePropertyChangedEventHandler: Guid = guidOf("1EEAE0CB-8F57-5C37-A087-A55D46E2FE3F")
    val WUX_NullablePropertyChangedEventHandler: Guid = guidOf("B1A920A9-C2F2-5453-A53E-66B1294A8BFE")
    val MUX_NullableNotifyCollectionChangedEventHandler: Guid = guidOf("779D5A21-0E7D-5476-BB90-27FA3B4B8DE5")
    val WUX_NullableNotifyCollectionChangedEventHandler: Guid = guidOf("A4FD5C6E-6549-59A9-86EF-5A490A1875D9")
}
