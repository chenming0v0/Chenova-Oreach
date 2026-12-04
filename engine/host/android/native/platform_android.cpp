// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include "platform/common.h"
#include <arpa/inet.h>
#include <netinet/in.h>
#include <pthread.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/uio.h>
#include <time.h>
#include <unistd.h>
#include <cerrno>
#include <cstring>
namespace platf {
std::filesystem::path appdata() {
  // config.cpp 的静态默认值不能读取尚未初始化的活动句柄；prepare 会覆盖所有实际使用路径。
  return std::filesystem::path(".");
}
std::string get_host_name(){char name[256]{};return gethostname(name,sizeof(name)-1)==0?name:"Oreach Android";}
std::string get_mac_address(const std::string_view &){return {}; /* Android 应用不可读取真实硬件 MAC。 */}
std::pair<uint16_t,std::string> from_sockaddr_ex(const sockaddr *sa){
  char text[INET6_ADDRSTRLEN]{};const void *address=nullptr;uint16_t port=0;
  if(sa->sa_family==AF_INET){auto p=reinterpret_cast<const sockaddr_in *>(sa);address=&p->sin_addr;port=p->sin_port;}
  else if(sa->sa_family==AF_INET6){auto p=reinterpret_cast<const sockaddr_in6 *>(sa);address=&p->sin6_addr;port=p->sin6_port;}
  else return {};
  return inet_ntop(sa->sa_family,address,text,sizeof(text))?std::make_pair(port,std::string(text)):std::pair<uint16_t,std::string>{};
}
std::string from_sockaddr(const sockaddr *sa){return from_sockaddr_ex(sa).second;}
void set_thread_name(std::string_view name){std::string n(name.substr(0,15));pthread_setname_np(pthread_self(),n.c_str());}
void adjust_thread_priority(thread_priority_e p){
  int value=p==thread_priority_e::low?10:p==thread_priority_e::normal?0:p==thread_priority_e::high?-4:-8;
  if(setpriority(PRIO_PROCESS,gettid(),value)!=0)BOOST_LOG(debug)<<"Android priority not granted: "<<errno;
}
class Timer final:public high_precision_timer {
 public:
  void sleep_for(const std::chrono::nanoseconds &duration) override {
    timespec end{};clock_gettime(CLOCK_MONOTONIC,&end);auto ns=duration.count()+end.tv_nsec;
    end.tv_sec+=ns/1000000000;end.tv_nsec=ns%1000000000;
    while(clock_nanosleep(CLOCK_MONOTONIC,TIMER_ABSTIME,&end,nullptr)==EINTR){}
  }
  explicit operator bool() override {timespec t{};return clock_getres(CLOCK_MONOTONIC,&t)==0;}
};
std::unique_ptr<high_precision_timer> create_high_precision_timer(){return std::make_unique<Timer>();}
bool send(send_info_t &s){
  boost::asio::ip::udp::endpoint destination(s.target_address,s.target_port);
  iovec buffers[2]={{const_cast<char *>(s.header),s.header_size},{const_cast<char *>(s.payload),s.payload_size}};
  msghdr msg{};msg.msg_name=destination.data();msg.msg_namelen=destination.size();msg.msg_iov=buffers;msg.msg_iovlen=2;
  ssize_t result;do{result=sendmsg(static_cast<int>(s.native_socket),&msg,MSG_NOSIGNAL);}while(result<0&&errno==EINTR);
  if(result!=static_cast<ssize_t>(s.header_size+s.payload_size)){BOOST_LOG(warning)<<"Android UDP send failed: "<<errno;return false;}return true;
}
bool send_batch(const batched_send_info_t &b){
  // Android 首轮逐数据报 sendmsg，保持上游的每包边界与 FEC 缓冲布局。
  for(size_t i=b.block_offset;i<b.block_offset+b.block_count;++i){
    auto payload=b.buffer_for_payload_offset(i*b.payload_size);
    if(!payload.buffer||payload.size<b.payload_size)return false;
    send_info_t s{b.headers?b.headers+i*b.header_size:nullptr,b.header_size,payload.buffer,b.payload_size,b.native_socket,b.target_address,b.target_port,b.source_address};
    if(!send(s))return false;
  }return true;
}
class Qos final:public deinit_t{
 public:
  Qos(int socket,int level,int option,int previous):socket_(socket),level_(level),option_(option),previous_(previous){}
  ~Qos() override {setsockopt(socket_,level_,option_,&previous_,sizeof(previous_));}
 private:int socket_,level_,option_,previous_;
};
std::unique_ptr<deinit_t> enable_socket_qos(uintptr_t socket,boost::asio::ip::address &address,uint16_t,qos_data_type_e type,bool enable){
  if(!enable)return nullptr;
  int level=address.is_v4()?IPPROTO_IP:IPPROTO_IPV6,option=address.is_v4()?IP_TOS:IPV6_TCLASS,previous=0;
  socklen_t length=sizeof(previous);if(getsockopt(socket,level,option,&previous,&length)!=0)return nullptr;
  int value=(type==qos_data_type_e::audio?46:34)<<2;
  if(setsockopt(socket,level,option,&value,sizeof(value))!=0)return nullptr;
  return std::make_unique<Qos>(socket,level,option,previous);
}
void streaming_will_start(){if(auto h=oreach::android_host::active_host())h->emit(OREACH_MEDIA_EVENT_HOST_ACTIVE);}
void streaming_will_stop(){if(auto h=oreach::android_host::active_host();h&&!h->interrupted)h->stop_request("peer_closed");}
std::vector<supported_gamepad_t> &supported_gamepads(input_t *){static std::vector<supported_gamepad_t> none;return none;}
}
