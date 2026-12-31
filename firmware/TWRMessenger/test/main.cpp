#include "check.h"
int g_checks = 0, g_failures = 0;
void test_codec();
void test_modem();
void test_ble();
void test_delivery();
int main() {
    struct { const char* name; void (*fn)(); } suites[] = {
        {"codec", test_codec}, {"modem", test_modem}, {"ble", test_ble}, {"delivery", test_delivery}};
    for (auto& s : suites) {
        const int before = g_failures;
        printf("[%s]\n", s.name);
        s.fn();
        printf("  %s\n", g_failures == before ? "ok" : "FAILED");
    }
    printf("%d checks, %d failures\n", g_checks, g_failures);
    return g_failures != 0;
}
