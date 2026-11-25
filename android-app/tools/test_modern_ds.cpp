#include "../app/src/main/cpp/ds_options.h"
#include <cassert>
int main() {
    retro_core_option_value values[] = {{"auto",nullptr},{"touch",nullptr},{nullptr,nullptr}};
    assert(std::strcmp(ArcModernDsValue("melonds_touch_mode", values), "touch") == 0);
    assert(ArcModernDsValue("melonds_console_mode", values) == nullptr);
    assert(ArcDsPointerY(-32768,true,true)==0);
    assert(ArcDsPointerY(-1,true,true)==32767);
    assert(ArcDsPointerY(0,true,true)==-32768);
    assert(ArcDsPointerY(32767,true,true)==-1);
    assert(ArcDsPointerY(1234,true,false)==1234);
    assert(ArcDsPointerY(1234,false,true)==-1234);
}
