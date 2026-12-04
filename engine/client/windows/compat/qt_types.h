// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <algorithm>
#include <cctype>
#include <chrono>
#include <climits>
#include <condition_variable>
#include <cstdlib>
#include <deque>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <utility>
#include <vector>
#define Q_UNUSED(x) (void)(x)
namespace Qt { enum CaseSensitivity { CaseInsensitive, CaseSensitive }; }
template<class T> const T& qMin(const T& a, const T& b) { return std::min(a,b); }
template<class T> const T& qMax(const T& a, const T& b) { return std::max(a,b); }
class QByteArray {
    std::vector<char> bytes_;
    size_t size_ = 0;
    bool null_ = true;
public:
    QByteArray() = default;
    QByteArray(int size, char value) : bytes_(size_t(size)+1,value), size_(size), null_(false) { bytes_[size_] = 0; }
    QByteArray(const char* data, int size) : bytes_(data,data+size), size_(size), null_(false) { bytes_.push_back(0); }
    QByteArray(const char* data) { if(data) *this=QByteArray(data,int(std::char_traits<char>::length(data))); }
    // 上游在 reserve 后直接写 capacity；这里提供已构造、清零且可写的存储。
    void reserve(int size) { if(bytes_.size()<size_t(size)+1) bytes_.resize(size_t(size)+1,0); }
    char* data() { return bytes_.data(); }
    const char* constData() const { return bytes_.empty()?"":bytes_.data(); }
    operator const char*() const { return constData(); }
    int size() const { return int(size_); }
    int length() const { return int(size_); }
    bool isEmpty() const { return size_==0; }
    bool isNull() const { return null_; }
    bool operator==(const char* other) const { return std::string(constData(),size_)==other; }
    bool operator!=(const char* other) const { return !(*this==other); }
};
class QString {
    std::string text_;
public:
    QString() = default;
    QString(const char* s) : text_(s?s:"") {}
    QString(const QByteArray& s) : text_(s.constData(),s.size()) {}
    explicit QString(std::string s) : text_(std::move(s)) {}
    static QString fromUtf8(const char* s) { return QString(s); }
    bool isEmpty() const { return text_.empty(); }
    QByteArray toUtf8() const { return QByteArray(text_.data(),int(text_.size())); }
    QString arg(const char* value) const { auto s=text_; auto p=s.find("%1"); if(p!=s.npos)s.replace(p,2,value);return QString(s); }
    QString toUpper() const { auto s=text_;for(char& c:s)c=char(std::toupper(static_cast<unsigned char>(c)));return QString(s); }
    bool endsWith(const char* suffix, Qt::CaseSensitivity cs) const {
        std::string tail=suffix;if(tail.size()>text_.size())return false;
        auto s=text_.substr(text_.size()-tail.size());
        if(cs==Qt::CaseInsensitive) { for(char& c:s)c=char(std::tolower(static_cast<unsigned char>(c)));for(char& c:tail)c=char(std::tolower(static_cast<unsigned char>(c))); }
        return s==tail;
    }
    bool operator<(const QString& other) const { return text_<other.text_; }
    friend bool operator!=(const char* a,const QString& b) { return a!=b.text_; }
};
inline QByteArray qgetenv(const char* name) { return QByteArray(std::getenv(name)); }
inline int qEnvironmentVariableIntValue(const char* name) { auto p=std::getenv(name);return p?int(std::strtol(p,nullptr,10)):0; }
class QSize {
    int w_,h_;
public:
    QSize(int w=0,int h=0) : w_(w),h_(h) {}
    int width() const { return w_; } int height() const { return h_; }
};
template<class T> class QQueue : public std::deque<T> {
public:
    void enqueue(const T& value) { this->push_back(value); }
    T dequeue() { auto v=std::move(this->front());this->pop_front();return v; }
    T& head() { return this->front(); }
    bool isEmpty() const { return this->empty(); }
    int count() const { return int(this->size()); }
};
template<class T> class QSet : public std::set<T> {
public: bool contains(const T& value) const { return this->find(value)!=this->end(); }
};
template<class K,class V> class QMap : public std::map<K,V> {
public:
    using std::map<K,V>::map;
    V value(const K& key,const V& fallback) const { auto i=this->find(key);return i==this->end()?fallback:i->second; }
};
using QMutex = std::mutex;
class QMutexLocker {
    std::unique_lock<QMutex> lock_;
public:
    explicit QMutexLocker(QMutex* mutex) : lock_(*mutex) {}
    void unlock() { lock_.unlock(); } void relock() { lock_.lock(); }
};
class QWaitCondition {
    std::condition_variable cv_;
public:
    bool wait(QMutex* mutex,unsigned long timeout=ULONG_MAX) {
        std::unique_lock<QMutex> lock(*mutex,std::adopt_lock);
        bool signalled=true;
        if(timeout==ULONG_MAX)cv_.wait(lock);
        else signalled=cv_.wait_for(lock,std::chrono::milliseconds(timeout))!=std::cv_status::timeout;
        lock.release();return signalled;
    }
    void wakeAll() { cv_.notify_all(); } void wakeOne() { cv_.notify_one(); }
};
