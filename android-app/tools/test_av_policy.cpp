#include "../app/src/main/cpp/av_policy.h"
#include <cassert>
#include <cstring>
#include <limits>
#include <iostream>
int main() {
    retro_system_av_info initial = {{256,384,256,384,2.0f/3}, {59.8983078003,32768}};
    auto current=initial, next=initial;
    assert(!ArcApplySystemAvInfo(current,&next,true,true));
    next.timing.fps=50;assert(!ArcApplySystemAvInfo(current,&next,true,true));assert(current.timing.fps==50);
    next.geometry={512,768,512,768,2.0f/3};assert(!ArcApplySystemAvInfo(current,&next,true,true));assert(current.geometry.base_width==512);
    auto accepted=current;
    auto reject=[&](const retro_system_av_info *p,bool software=true,bool inRun=true) {
        assert(ArcApplySystemAvInfo(current,p,software,inRun));assert(std::memcmp(&current,&accepted,sizeof(current))==0);
    };
    reject(nullptr);reject(&next,true,false);
    next=accepted;next.timing.sample_rate=44100;reject(&next);
    next=accepted;next.timing.fps=std::numeric_limits<double>::quiet_NaN();reject(&next);
    next=accepted;next.timing.fps=0;reject(&next);
    next=accepted;next.geometry.base_width=0;reject(&next);
    next=accepted;next.geometry.max_width=1;reject(&next);
    next=accepted;next.geometry.max_height=16385;reject(&next);
    next=accepted;next.geometry.aspect_ratio=1;reject(&next);
    next=accepted;next.geometry={256,384,256,384,2.0f/3};reject(&next,false,true);
    current=initial;next=initial;assert(!ArcApplySystemAvInfo(current,&next,false,true));
    std::cout<<"AV acceptance/rejection and unchanged-state regressions passed\n";
}
