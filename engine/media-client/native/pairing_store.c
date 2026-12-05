// SPDX-License-Identifier: AGPL-3.0-only
#include "bridge.h"
namespace om {
int read_secret(Client& c,const std::string& key,Secret& value) {
    auto k=bytes(key.data(),key.size()); auto out=OM_INIT(oreach_media_buffer_v1);
    int rc=c.secrets.read(c.secrets.userdata,&k,&out,nullptr);
    if(rc==OREACH_MEDIA_NOT_FOUND) return rc;
    require((rc==OREACH_MEDIA_BUFFER_TOO_SMALL || rc==0) && out.written<=65536,-26,6,"读取安全存储长度失败");
    value.data.resize(out.written); out.data=value.data.data(); out.capacity=value.data.size(); out.written=0;
    rc=c.secrets.read(c.secrets.userdata,&k,&out,nullptr);
    require(rc==0 && out.written<=out.capacity,-26,6,"读取安全存储失败"); value.data.resize(out.written); return 0;
}
void write_secret(Client& c,const std::string& key,const std::vector<uint8_t>& value) {
    cancelled(c,6); auto k=bytes(key.data(),key.size()),v=bytes(value.data(),value.size());
    int rc=c.secrets.write(c.secrets.userdata,&k,&v,nullptr);
    require(rc==0,-26,6,"安全存储持久化失败");
}
static std::vector<uint8_t> bio_bytes(BIO* bio) {
    char* p=nullptr; auto size=BIO_get_mem_data(bio,&p);
    require(size>0,-26,6,"身份编码失败"); return {(uint8_t*)p,(uint8_t*)p+size};
}
static std::string digest(const std::vector<uint8_t>& der) {
    unsigned char out[32]; unsigned n=0;
    require(EVP_Digest(der.data(),der.size(),out,&n,EVP_sha256(),nullptr)==1 && n==32,-25,6,"证书指纹计算失败");
    static const char h[]="0123456789abcdef"; std::string s;
    for(auto b:out) { s+=h[b>>4]; s+=h[b&15]; } return s;
}
void init_identity(Client& c) {
    Secret id; require(read_secret(c,"gamestream/v1/local/client_unique_id",id)==0,-28,6,"设备唯一标识尚未持久化");
    require(std::string(id.data.begin(),id.data.end())==c.unique_id,-2,6,"客户端标识与安全存储不一致");
    Secret peer_id;
    if(read_secret(c,c.secret_namespace+"client_unique_id",peer_id)==OREACH_MEDIA_NOT_FOUND)
        write_secret(c,c.secret_namespace+"client_unique_id",id.data);
    else require(peer_id.data==id.data,-19,6,"peer配对身份与本机标识不一致");
    auto cert_rc=read_secret(c,c.secret_namespace+"client_certificate_pem",c.certificate);
    auto key_rc=read_secret(c,c.secret_namespace+"client_private_key_pem",c.private_key);
    require((cert_rc==0)==(key_rc==0),-26,6,"配对身份不完整，需恢复安全存储");
    if(cert_rc==OREACH_MEDIA_NOT_FOUND) {
        CERT_KEY_PAIR pair=mkcert_generate();
        std::unique_ptr<CERT_KEY_PAIR,void(*)(CERT_KEY_PAIR*)> release(&pair,[](CERT_KEY_PAIR* p){mkcert_free(*p);});
        require(pair.x509 && pair.pkey,-25,6,"上游客户端证书生成失败");
        std::unique_ptr<BIO,decltype(&BIO_free)> cert(BIO_new(BIO_s_mem()),BIO_free), key(BIO_new(BIO_s_mem()),BIO_free);
        require(cert && key && PEM_write_bio_X509(cert.get(),pair.x509)==1 && PEM_write_bio_PrivateKey(key.get(),pair.pkey,nullptr,nullptr,0,nullptr,nullptr)==1,-25,6,"客户端身份编码失败");
        c.certificate.data=bio_bytes(cert.get()); c.private_key.data=bio_bytes(key.get());
        char* raw=nullptr; auto len=BIO_get_mem_data(key.get(),&raw); OPENSSL_cleanse(raw,len);
        write_secret(c,c.secret_namespace+"client_private_key_pem",c.private_key.data);
        try { write_secret(c,c.secret_namespace+"client_certificate_pem",c.certificate.data); }
        catch(...) { auto name=c.secret_namespace+"client_private_key_pem"; auto k=bytes(name.data(),name.size()); c.secrets.remove(c.secrets.userdata,&k,nullptr); throw; }
    }
    if(read_secret(c,c.secret_namespace+"server_certificate_der",c.server_der)==0)
        require(digest(c.server_der.data)==c.fingerprint,-19,6,"host证书与已配对身份不一致");
}
}
extern "C" int oreach_gs_identity(char* id,size_t id_size,X509** cert,EVP_PKEY** key,char* hex,size_t hex_size) {
    try {
        auto c=om::active.load(); if(!c) return GS_FAILED;
        om::require(c->unique_id.size()<id_size && c->certificate.data.size()*2+1<=hex_size,-2,6,"上游身份容量不足");
        memcpy(id,c->unique_id.c_str(),c->unique_id.size()+1);
        BIO* cb=BIO_new_mem_buf(c->certificate.data.data(),(int)c->certificate.data.size());
        BIO* kb=BIO_new_mem_buf(c->private_key.data.data(),(int)c->private_key.data.size());
        *cert=PEM_read_bio_X509(cb,nullptr,nullptr,nullptr); *key=PEM_read_bio_PrivateKey(kb,nullptr,nullptr,nullptr); BIO_free(cb); BIO_free(kb);
        if(!*cert || !*key || X509_check_private_key(*cert,*key)!=1) return GS_FAILED;
        const char h[]="0123456789abcdef"; size_t i=0;
        for(auto b:c->certificate.data) { hex[i++]=h[b>>4]; hex[i++]=h[b&15]; } hex[i]=0; return GS_OK;
    } catch(...) { return GS_FAILED; }
}
extern "C" unsigned short oreach_gs_https_port(void) { auto c=om::active.load(); return c?(unsigned short)(c->config["endpoint"]["base_port"].get<int>()-5):0; }
extern "C" int oreach_gs_has_pin(void) { auto c=om::active.load(); return c && (!c->server_der.data.empty() || !c->candidate_der.data.empty()); }
extern "C" int oreach_gs_resume(void) { auto c=om::active.load(); return c && c->resume; }
extern "C" int oreach_gs_valid_hex(const char* p,size_t min,size_t max) {
    if(!p) return 0; size_t n=strlen(p); if(n<min||n>max||n%2) return 0;
    for(size_t i=0;i<n;i++) if(!((p[i]>='0'&&p[i]<='9')||(p[i]>='a'&&p[i]<='f')||(p[i]>='A'&&p[i]<='F'))) return 0;
    return 1;
}
extern "C" int oreach_gs_candidate(const char* pem) {
    auto c=om::active.load(); if(!c) return GS_FAILED;
    try {
        BIO* b=BIO_new_mem_buf(pem,-1); X509* x=PEM_read_bio_X509(b,nullptr,nullptr,nullptr); BIO_free(b);
        std::unique_ptr<X509,decltype(&X509_free)> guard(x,X509_free); if(!x) return GS_INVALID;
        int len=i2d_X509(x,nullptr); om::require(len>0 && len<=16384,-16,6,"服务器证书格式无效");
        c->candidate_der.data.resize(len); auto p=c->candidate_der.data.data(); i2d_X509(x,&p);
        if(om::digest(c->candidate_der.data)!=c->fingerprint || (!c->server_der.data.empty() && c->server_der.data!=c->candidate_der.data)) {
            c->transport_error=OREACH_MEDIA_CERTIFICATE_CHANGED; c->candidate_der.data.clear(); return GS_FAILED;
        }
        return GS_OK;
    } catch(...) { return GS_FAILED; }
}
extern "C" int oreach_gs_commit_candidate(void) {
    auto c=om::active.load(); if(!c || c->candidate_der.data.empty()) return GS_FAILED;
    try { om::write_secret(*c,c->secret_namespace+"server_certificate_der",c->candidate_der.data); c->server_der.data=c->candidate_der.data; return GS_OK; }
    catch(const om::Failure& e) { c->transport_error=e.code; return GS_FAILED; }
    catch(...) { c->transport_error=OREACH_MEDIA_IO; return GS_FAILED; }
}
