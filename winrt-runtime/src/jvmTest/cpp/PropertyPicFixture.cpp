#include <winrt/Windows.Foundation.h>

// box_value(int32_t) can delegate to WinTypes. Force the primary interface
// and its immutable vtable into this test image.
struct IntBox : winrt::implements<IntBox, winrt::Windows::Foundation::IReference<int32_t>> {
    winrt::hstring GetRuntimeClassName() const {
        return L"Windows.Foundation.IReference`1<Int32>";
    }
    int32_t Value() const noexcept { return 789; }
};

extern "C" __declspec(dllexport) void* make_int_box() {
    return winrt::detach_abi(winrt::make<IntBox>());
}
