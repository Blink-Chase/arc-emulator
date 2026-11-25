/* Standalone developer probe. Not compiled into Arc or shipped in its APK.
 * Uses original ROM read-only and private disposable system/save copies.
 * Usage: probe CORE ROM SOURCE_SYSTEM|- PRIVATE_RUN_ROOT JIT AV_ACCEPT PORT HOLD_ROM FRAMES
 */
#include "../app/src/main/cpp/libretro.h"
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <sys/stat.h>
#include <unistd.h>
#include <math.h>
static uint32_t last_frame[256*384]; static bool have_frame;
static const char *keys[512], *values[512]; static unsigned option_count;
static char system_dir[1024],save_dir[1024]; static const char *jit;
static struct retro_system_av_info av; static bool accept_av; static unsigned video_count,audio_count,polls,requests;
static void log_cb(enum retro_log_level level,const char *fmt,...) {
 static unsigned n; if(n++>80 && level<RETRO_LOG_WARN)return;
 va_list ap;va_start(ap,fmt);fputs("CORE ",stdout);vfprintf(stdout,fmt,ap);va_end(ap);
}
static void option(const char *key,const char *value,const struct retro_core_option_value *legal) {
 if(!key||!value||option_count>=512)return;
 const char *wanted=strcmp(key,"melonds_jit_enable")==0?jit:NULL;
 if(strcmp(key,"melonds_touch_mode")==0)wanted="Touch";
 if(wanted && legal)for(unsigned i=0;i<RETRO_NUM_CORE_OPTION_VALUES_MAX&&legal[i].value;i++)
  if(strcmp(legal[i].value,wanted)==0){value=legal[i].value;break;}
 keys[option_count]=key;values[option_count++]=value;
 printf("OPTION %s=%s LEGAL",key,value); if(legal)for(unsigned i=0;i<RETRO_NUM_CORE_OPTION_VALUES_MAX&&legal[i].value;i++)printf("|%s",legal[i].value);puts("");
}
static void register_v1(const struct retro_core_option_definition *p){if(p)for(;p->key;p++)option(p->key,p->default_value,p->values);}
static bool env(unsigned cmd,void *data) {
 switch(cmd) {
 case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:*(unsigned*)data=1;return true;
 case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:register_v1(data);return true;
 case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL:{const struct retro_core_options_intl *i=data;register_v1(i->us?i->us:i->local);return true;}
 case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:{const struct retro_core_options_v2 *o=data;if(o&&o->definitions)for(const struct retro_core_option_v2_definition *p=o->definitions;p->key;p++)option(p->key,p->default_value,p->values);return true;}
 case RETRO_ENVIRONMENT_GET_VARIABLE:{struct retro_variable *v=data;v->value=NULL;for(unsigned i=0;i<option_count;i++)if(strcmp(v->key,keys[i])==0){v->value=values[i];return true;}return false;}
 case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:{static bool first=true;*(bool*)data=first;first=false;return true;}
 case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:*(const char**)data=system_dir;return true;
 case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
 case RETRO_ENVIRONMENT_GET_CORE_ASSETS_DIRECTORY:*(const char**)data=save_dir;return true;
 case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:((struct retro_log_callback*)data)->log=log_cb;return true;
 case RETRO_ENVIRONMENT_GET_LANGUAGE:*(unsigned*)data=RETRO_LANGUAGE_ENGLISH;return true;
 case RETRO_ENVIRONMENT_GET_USERNAME:*(const char**)data="Player";return true;
 case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:printf("PIXEL %d\n",*(int*)data);return *(int*)data>=0&&*(int*)data<=2;
 case RETRO_ENVIRONMENT_GET_CAN_DUPE:*(bool*)data=false;return true;
 case RETRO_ENVIRONMENT_GET_FASTFORWARDING:*(bool*)data=false;return true;
 case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:return true;
 case RETRO_ENVIRONMENT_GET_INPUT_DEVICE_CAPABILITIES:*(uint64_t*)data=(1ULL<<1)|(1ULL<<2)|(1ULL<<5)|(1ULL<<6);return true;
 case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
 case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
 case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY:
 case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:return true;
 case RETRO_ENVIRONMENT_SET_GEOMETRY:if(!data)return false;av.geometry=*(struct retro_game_geometry*)data;return true;
 case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO:{requests++;if(!data)return false;const struct retro_system_av_info *p=data;
  printf("AV32 request=%u base=%ux%u max=%ux%u aspect=%.9g fps=%.12g sample=%.12g accept=%d\n",requests,p->geometry.base_width,p->geometry.base_height,p->geometry.max_width,p->geometry.max_height,p->geometry.aspect_ratio,p->timing.fps,p->timing.sample_rate,accept_av);
  if(!accept_av)return false;
  if(!p->geometry.base_width||!p->geometry.base_height||p->geometry.base_width>16384||p->geometry.base_height>16384||!isfinite(p->timing.fps)||p->timing.fps<=0||!isfinite(p->timing.sample_rate)||p->timing.sample_rate<=0)return false;
  av=*p;return true;}
 default:printf("ENV_UNSUPPORTED %u\n",cmd);return false;
 }
}
static void video(const void *data,unsigned w,unsigned h,size_t pitch){if(data && w==256 && h==384 && pitch>=1024){for(unsigned y=0;y<384;y++)memcpy(last_frame+y*256,(const char*)data+y*pitch,1024);have_frame=true;}if(video_count++==0)printf("FIRST_VIDEO %ux%u pitch=%zu data=%s\n",w,h,pitch,data?"present":"duplicate");}
static void sample(int16_t l,int16_t r){(void)l;(void)r;audio_count++;}
static size_t batch(const int16_t *data,size_t n){(void)data;audio_count+=(unsigned)n;return n;}
static void poll(void){polls++;}
static int16_t input(unsigned port,unsigned device,unsigned index,unsigned id){(void)port;(void)device;(void)index;(void)id;return 0;}
static int copy_optional(const char *source,const char *name){char from[2048],to[2048];snprintf(from,sizeof(from),"%s/%s",source,name);snprintf(to,sizeof(to),"%s/%s",system_dir,name);FILE *in=fopen(from,"rb");if(!in){printf("SYSTEM_FILE %s missing\n",name);return 0;}FILE *out=fopen(to,"wb");if(!out){fclose(in);return -1;}char b[32768];size_t n;while((n=fread(b,1,sizeof(b),in)))if(fwrite(b,1,n,out)!=n){fclose(in);fclose(out);return -1;}int failed=ferror(in);fclose(in);fflush(out);fsync(fileno(out));fclose(out);printf("SYSTEM_FILE %s copied for isolated test\n",name);return failed?-1:0;}
#define LOAD(name) __typeof__(&name) fn_##name=(__typeof__(&name))dlsym(handle,#name);if(!fn_##name){fprintf(stderr,"Missing " #name "\n");return 3;}
int main(int argc,char **argv){setvbuf(stdout,NULL,_IONBF,0);if(argc!=10){fprintf(stderr,"Usage: probe CORE ROM SOURCE_SYSTEM|- PRIVATE_RUN_ROOT JIT AV_ACCEPT PORT HOLD_ROM FRAMES\n");return 2;}
 jit=argv[5];accept_av=atoi(argv[6]);unsigned port=(unsigned)atoi(argv[7]);bool hold=atoi(argv[8]);unsigned frames=(unsigned)atoi(argv[9]);
 if(strcmp(jit,"enabled")&&strcmp(jit,"disabled"))return 2;
 if(mkdir(argv[4],0700)!=0){perror("Private run root must be unused");return 2;}
 snprintf(system_dir,sizeof(system_dir),"%s/system",argv[4]);snprintf(save_dir,sizeof(save_dir),"%s/saves",argv[4]);mkdir(system_dir,0700);mkdir(save_dir,0700);
 if(strcmp(argv[3],"-")&&(copy_optional(argv[3],"bios7.bin")||copy_optional(argv[3],"bios9.bin")||copy_optional(argv[3],"firmware.bin")))return 2;
 printf("PROBE page_size=%ld jit=%s av_accept=%d port=%u hold=%d frames=%u\n",sysconf(_SC_PAGESIZE),jit,accept_av,port,hold,frames);
 void *handle=dlopen(argv[1],RTLD_NOW|RTLD_LOCAL);if(!handle){fprintf(stderr,"dlopen %s\n",dlerror());return 3;}
 LOAD(retro_get_system_info);LOAD(retro_set_environment);LOAD(retro_set_video_refresh);LOAD(retro_set_audio_sample);LOAD(retro_set_audio_sample_batch);LOAD(retro_set_input_poll);LOAD(retro_set_input_state);LOAD(retro_init);LOAD(retro_load_game);LOAD(retro_get_system_av_info);LOAD(retro_set_controller_port_device);LOAD(retro_run);LOAD(retro_unload_game);LOAD(retro_deinit);
 struct retro_system_info info={0};fn_retro_get_system_info(&info);printf("IDENTITY %s %s fullpath=%d\n",info.library_name,info.library_version,info.need_fullpath);
 fn_retro_set_environment(env);fn_retro_set_video_refresh(video);fn_retro_set_audio_sample(sample);fn_retro_set_audio_sample_batch(batch);fn_retro_set_input_poll(poll);fn_retro_set_input_state(input);fn_retro_init();
 FILE *rom=fopen(argv[2],"rb");if(!rom){perror("ROM");return 4;}fseek(rom,0,SEEK_END);long size=ftell(rom);rewind(rom);void *data=malloc((size_t)size);if(size<=0||!data||fread(data,1,(size_t)size,rom)!=(size_t)size)return 4;fclose(rom);
 struct retro_game_info game={argv[2],data,(size_t)size,NULL};bool loaded=fn_retro_load_game(&game);printf("LOAD %d bytes=%ld\n",loaded,size);if(!loaded)return 5;
 if(!hold){free(data);data=NULL;}
 fn_retro_set_controller_port_device(0,port);fn_retro_get_system_av_info(&av);printf("INITIAL_AV %ux%u max=%ux%u fps=%.12g sample=%.12g\n",av.geometry.base_width,av.geometry.base_height,av.geometry.max_width,av.geometry.max_height,av.timing.fps,av.timing.sample_rate);
 for(unsigned i=0;i<frames;i++){fn_retro_run();if(i<3)printf("RUN_OK %u\n",i+1);}
 printf("COMPLETE frames=%u video=%u audio_frames=%u polls=%u av_requests=%u\n",frames,video_count,audio_count,polls,requests);
 if(have_frame){char image[1200];snprintf(image,sizeof(image),"%s/last.ppm",argv[4]);FILE *f=fopen(image,"wb");if(f){fprintf(f,"P6\n256 384\n255\n");for(unsigned i=0;i<256*384;i++){unsigned char rgb[3]={(last_frame[i]>>16)&255,(last_frame[i]>>8)&255,last_frame[i]&255};fwrite(rgb,1,3,f);}fclose(f);}}
 fn_retro_unload_game();fn_retro_deinit();free(data);dlclose(handle);return 0;
}
