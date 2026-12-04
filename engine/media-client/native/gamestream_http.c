// SPDX-License-Identifier: AGPL-3.0-only
#include "bridge.h"
namespace om {
void init_http() {
    static std::once_flag init;
    std::call_once(init,[]{
        require(curl_global_init(CURL_GLOBAL_DEFAULT)==CURLE_OK,-26,6,"libcurl初始化失败");
        auto info=curl_version_info(CURLVERSION_NOW);
        require(info && info->ssl_version && std::string(info->ssl_version).find("OpenSSL")==0,-3,6,"GameStream HTTP需要OpenSSL版libcurl");
    });
}
static int verify_certificate(X509_STORE_CTX* context,void* userdata) {
    auto c=(Client*)userdata;
    X509* cert=X509_STORE_CTX_get0_cert(context); if(!cert) return 0;
    int n=i2d_X509(cert,nullptr); if(n<=0 || n>16384) return 0;
    unsigned char* der=nullptr; n=i2d_X509(cert,&der);
    const auto& pin=c->server_der.data.empty()?c->candidate_der.data:c->server_der.data;
    bool equal=n>0 && pin.size()==(size_t)n && CRYPTO_memcmp(pin.data(),der,n)==0;
    OPENSSL_free(der);
    if(!equal) { c->transport_error=OREACH_MEDIA_CERTIFICATE_CHANGED; X509_STORE_CTX_set_error(context,X509_V_ERR_APPLICATION_VERIFICATION); }
    else X509_STORE_CTX_set_error(context,X509_V_OK);
    return equal?1:0;
}
static CURLcode ssl_context(CURL*,void* context,void* userdata) {
    auto c=(Client*)userdata; auto ctx=(SSL_CTX*)context;
    if(c->server_der.data.empty() && c->candidate_der.data.empty()) return CURLE_PEER_FAILED_VERIFICATION;
    SSL_CTX_set_cert_verify_callback(ctx,verify_certificate,c);
    return CURLE_OK;
}
static size_t receive(char* ptr,size_t size,size_t nmemb,void* userdata) {
    auto data=(HTTP_DATA*)userdata; size_t n=size*nmemb;
    if(n>1024*1024 || data->size>1024*1024-n) return 0;
    auto p=(char*)realloc(data->memory,data->size+n+1); if(!p) return 0;
    data->memory=p; memcpy(p+data->size,ptr,n); data->size+=n; p[data->size]=0; return n;
}
static int progress(void*,curl_off_t,curl_off_t,curl_off_t,curl_off_t) { return oreach_moonlight_cancelled(); }
}
extern "C" int http_init(const char*,int) { try { om::init_http(); return GS_OK; } catch(...) { return GS_FAILED; } }
extern "C" PHTTP_DATA http_create_data(void) {
    auto d=(HTTP_DATA*)calloc(1,sizeof(HTTP_DATA)); if(d) { d->memory=(char*)calloc(1,1); if(!d->memory) { free(d); return nullptr; } } return d;
}
extern "C" void http_free_data(PHTTP_DATA d) { if(d) { free(d->memory); free(d); } }
extern "C" int http_request(char* url,PHTTP_DATA data) {
    auto c=om::active.load(); if(!c || !data || !url) return GS_FAILED;
    CURL* easy=nullptr; CURLM* multi=nullptr; int result=GS_IO_ERROR;
    std::string authority_pem;
    try {
        om::cancelled(*c,6); om::init_http();
        const std::string http="http://"+c->url_address+":"+std::to_string(c->server.httpPort)+"/";
        const std::string https="https://"+c->url_address+":"+std::to_string(oreach_gs_https_port())+"/";
        bool tls=std::string(url).rfind(https,0)==0;
        om::require(tls || std::string(url).rfind(http,0)==0,-2,5,"HTTP目的地址不属于当前route");
        easy=curl_easy_init(); multi=curl_multi_init(); om::require(easy&&multi,-26,6,"HTTP上下文创建失败");
        data->size=0; if(data->memory) data->memory[0]=0;
        curl_easy_setopt(easy,CURLOPT_URL,url);
        curl_easy_setopt(easy,CURLOPT_PROXY,"");
        curl_easy_setopt(easy,CURLOPT_PROTOCOLS_STR,"http,https");
        curl_easy_setopt(easy,CURLOPT_FOLLOWLOCATION,0L);
        curl_easy_setopt(easy,CURLOPT_NOSIGNAL,1L);
        curl_easy_setopt(easy,CURLOPT_CONNECTTIMEOUT_MS,5000L);
        curl_easy_setopt(easy,CURLOPT_TIMEOUT_MS,30000L);
        curl_easy_setopt(easy,CURLOPT_WRITEFUNCTION,om::receive);
        curl_easy_setopt(easy,CURLOPT_WRITEDATA,data);
        curl_easy_setopt(easy,CURLOPT_NOPROGRESS,0L);
        curl_easy_setopt(easy,CURLOPT_XFERINFOFUNCTION,om::progress);
        curl_easy_setopt(easy,CURLOPT_XFERINFODATA,c);
        curl_easy_setopt(easy,CURLOPT_VERBOSE,0L);
        struct curl_blob cert={c->certificate.data.data(),c->certificate.data.size(),CURL_BLOB_NOCOPY};
        struct curl_blob key={c->private_key.data.data(),c->private_key.data.size(),CURL_BLOB_NOCOPY};
        if(tls) {
            const auto& der=c->server_der.data.empty()?c->candidate_der.data:c->server_der.data;
            om::require(!der.empty(),-19,6,"HTTPS请求缺少配对证书");
            const unsigned char* ptr=der.data();
            std::unique_ptr<X509,decltype(&X509_free)> authority(d2i_X509(nullptr,&ptr,(long)der.size()),X509_free);
            std::unique_ptr<BIO,decltype(&BIO_free)> pem(BIO_new(BIO_s_mem()),BIO_free);
            om::require(authority&&pem&&PEM_write_bio_X509(pem.get(),authority.get())==1,-19,6,"固定证书解析失败");
            char* text=nullptr; long length=BIO_get_mem_data(pem.get(),&text); authority_pem.assign(text,length);
            struct curl_blob ca={authority_pem.data(),authority_pem.size(),CURL_BLOB_COPY};
            curl_easy_setopt(easy,CURLOPT_CAINFO_BLOB,&ca);
            curl_easy_setopt(easy,CURLOPT_SSL_VERIFYPEER,1L);
            // 端点为本机代理；身份由完整 DER 钉扎，不用代理 IP 匹配证书 DNS。
            curl_easy_setopt(easy,CURLOPT_SSL_VERIFYHOST,0L);
            curl_easy_setopt(easy,CURLOPT_SSL_CTX_FUNCTION,om::ssl_context);
            curl_easy_setopt(easy,CURLOPT_SSL_CTX_DATA,c);
            curl_easy_setopt(easy,CURLOPT_SSLCERTTYPE,"PEM"); curl_easy_setopt(easy,CURLOPT_SSLKEYTYPE,"PEM");
            curl_easy_setopt(easy,CURLOPT_SSLCERT_BLOB,&cert); curl_easy_setopt(easy,CURLOPT_SSLKEY_BLOB,&key);
            curl_easy_setopt(easy,CURLOPT_SSL_SESSIONID_CACHE,0L);
        }
        { std::lock_guard<std::mutex> lock(c->http_mutex); c->http_multi=multi; }
        om::require(curl_multi_add_handle(multi,easy)==CURLM_OK,-26,6,"HTTP请求添加失败");
        int running=1;
        while(running) {
            om::cancelled(*c,6);
            om::require(curl_multi_perform(multi,&running)==CURLM_OK,-26,6,"HTTP传输失败");
            if(running) om::require(curl_multi_poll(multi,nullptr,0,100,nullptr)==CURLM_OK,-26,6,"HTTP等待失败");
        }
        int left=0; CURLMsg* message;
        while((message=curl_multi_info_read(multi,&left))) if(message->msg==CURLMSG_DONE) {
            long code=0; curl_easy_getinfo(easy,CURLINFO_RESPONSE_CODE,&code);
            if(message->data.result==CURLE_OK && code==200) result=GS_OK;
            else if(message->data.result==CURLE_OPERATION_TIMEDOUT) c->transport_error=OREACH_MEDIA_TIMEOUT;
            else if(!c->transport_error) c->transport_error=OREACH_MEDIA_IO;
        }
    } catch(const om::Failure& e) { c->transport_error=e.code; }
    catch(...) { c->transport_error=OREACH_MEDIA_IO; }
    { std::lock_guard<std::mutex> lock(c->http_mutex); c->http_multi=nullptr; }
    if(multi && easy) curl_multi_remove_handle(multi,easy);
    if(easy) curl_easy_cleanup(easy); if(multi) curl_multi_cleanup(multi);
    return result;
}
