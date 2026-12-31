/* Single DELTA 3 Max Plus USB sample. No configuration commands, driver
 * detach, device identifiers in output, disk state or network access.
 * CDC framing and tags follow NUT drivers/ecoflow-cdc-protocol.c. */
#define _GNU_SOURCE
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

typedef uint8_t byte;
enum { MAX_FRAME = 2048 };
struct hid {
    unsigned status, soc, minutes;
    bool soc_valid, runtime_valid;
};
struct cdc {
    unsigned seen;
    uint32_t value[24]; /* floats use thousandths, integer tags use native units */
    unsigned station_c;
};

static unsigned le16(const byte *p) {
    return p[0] | ((unsigned)p[1] << 8);
}

static uint32_t le32(const byte *p) {
    return le16(p) | ((uint32_t)le16(p + 2) << 16);
}

/* A NULL report represents an incomplete or failed transfer. Only 07 is
 * required to establish AC presence. A reported zero is a valid reading. */
static bool parse_hid(struct hid *h, const byte *status, const byte *soc, const byte *runtime) {
    *h = (struct hid){0};
    if (!status || status[0] != 7) return false;
    h->status = le16(status + 1);
    if (!(h->status & 8)) return true;
    if (soc && soc[0] == 12 && soc[1] <= 100) {
        h->soc = soc[1];
        h->soc_valid = true;
    }
    if ((h->status & 3) == 2 && runtime && runtime[0] == 13) {
        unsigned minutes = le16(runtime + 1);
        if (minutes <= 7*24*60) {
            h->minutes = minutes;
            h->runtime_valid = true;
        }
    }
    return true;
}

static uint16_t crc16(const byte *p, size_t n) {
    uint16_t state = 0;
    while (n--) {
        state ^= *p++;
        for (int k = 0; k < 8; ++k)
            state = (state >> 1) ^ ((state & 1) ? 0xa001 : 0);
    }
    return state;
}

/* Fixed telemetry query 0x66/0x02. Only sequence and CRC vary. */
static void query(byte out[20], uint32_t seq) {
    const byte cmd[20] = {0xaa,3,0,0,0xde,0x2d,0,0,0,0,0xff,0xff,0x22,2,1,1,0x66,2};
    memcpy(out, cmd, 20);
    for (unsigned i = 0; i < 4; ++i) out[6+i] = (byte)(seq >> (8*i));
    unsigned crc = crc16(out, 18);
    out[18] = (byte)crc;
    out[19] = (byte)(crc >> 8);
}

static bool has(const struct cdc *c, unsigned tag) {
    return (c->seen & (1u << tag)) != 0;
}

/* Decode the magnitude of a binary32 word on ARM soft-float. Round to
 * thousandths. Reject NaN, infinities and out-of-range readings. */
static bool milli(uint32_t bits, bool magnitude, uint32_t *out) {
    unsigned exponent = (bits >> 23) & 255;
    if (!magnitude && bits > 0x80000000u) return false;
    if (exponent > 143) return false;
    if (exponent < 116) { *out = 0; return true; }
    uint64_t numerator = (uint64_t)((bits & 0x7fffff) | 0x800000) * 1000;
    unsigned shift = 150 - exponent;
    *out = (uint32_t)((numerator + (UINT64_C(1) << (shift-1))) >> shift);
    return *out <= 100000000;
}

static bool parse_frame(struct cdc *result, byte *frame, size_t n, uint32_t seq) {
    if (n < 24 || n > MAX_FRAME || le16(frame) != 0x03aa || le16(frame+2) + 20 != n ||
        le32(frame+6) != seq || crc16(frame, n) != 0) return false;
    n -= 2;
    for (size_t i = 18; i < n; ++i) frame[i] ^= frame[6];
    struct cdc next = {0};
    for (size_t p = 22; p < n; ) {
        if (n - p < 3) return false;
        unsigned id = le16(frame+p), len = frame[p+2];
        p += 3;
        if (n - p < len) return false;
        const byte *v = frame+p;
        p += len;
        if (!(id == 3 || id == 4 || (id >= 7 && id <= 18) || id == 23)) continue;
        if (has(&next, id) || ((id == 4 || id == 23) ? len < 2 : len != 4)) return false;
        next.seen |= 1u << id;
        uint32_t value;
        if (id == 4) {
            next.station_c = v[0];
            value = v[1];
        } else if (id == 3 || id == 13) {
            value = le32(v);
        } else if (id == 10 || id == 15 || id == 23) {
            value = le16(v);
        } else {
            if (!milli(le32(v), id == 14 || id >= 16, &value)) return false;
        }
        next.value[id] = value;
    }
    if (!has(&next, 7) || !has(&next, 8)) return false;
    *result = next;
    return true;
}

/* Keep partial frames across reads, discarding noise and unrelated replies. */
struct stream {
    byte data[MAX_FRAME];
    size_t used;
};

static bool feed(struct stream *s, struct cdc *result, byte b, uint32_t seq) {
    s->data[s->used++] = b;
    while (s->used) {
        if (s->data[0] == 0xaa && (s->used < 2 || s->data[1] == 3)) {
            if (s->used < 4) return false;
            size_t n = 20 + le16(s->data+2);
            if (n >= 24 && n <= MAX_FRAME) {
                if (s->used < n) return false;
                if (parse_frame(result, s->data, n, seq)) return true;
                s->used -= n;
                memmove(s->data, s->data+n, s->used);
                continue;
            }
        }
        --s->used;
        memmove(s->data, s->data+1, s->used);
    }
    return false;
}

static const char *boolean(bool b) {
    return b ? "true" : "false";
}

static void field(FILE *out, const char *sep, const char *key, unsigned value, bool scaled) {
    fprintf(out,"%s\"%s\":%u",sep,key,scaled ? value / 1000 : value);
    if (scaled && value % 1000) fprintf(out,".%03u",value % 1000);
}

static int emit(FILE *out, const struct hid *h, const struct cdc *c) {
    if (!h && !c) return 1;
    fputs("{\"metrics\":{",out);
    const char *sep = "";
    if (h && (h->status & 8)) {
        unsigned dir = h->status & 3;
        if (h->soc_valid) {
            field(out,sep,"battery_soc_pct",h->soc,false);
            sep = ",";
        }
        if (dir != 3) {
            field(out,sep,"battery_direction",(unsigned[]){0,2,1}[dir],false);
            sep = ",";
            if (dir == 2 && h->runtime_valid)
                field(out,sep,"discharge_remaining_min",h->minutes,false);
        }
    }
    if (c) {
        static const char *const names[19] = {
            [4]="battery_temperature_c", [9]="ac_input_w", [14]="ac_output_w",
            [15]="ac_output_frequency_hz", [16]="dc_output_w"
        };
        field(out,sep,"output_total_w",c->value[7],true);
        field(out,",","input_total_w",c->value[8],true);
        for (unsigned i = 0; i < 19; ++i)
            if (names[i] && has(c,i)) field(out,",",names[i],c->value[i],i != 4 && i != 15);
        if (has(c,17) && has(c,18))
            field(out,",","usb_output_w",c->value[17]+c->value[18],true);
    }
    fprintf(out,"},\"extra\":{\"usb\":{\"version\":1,\"hid_ok\":%s,\"cdc_ok\":%s",
            boolean(h != NULL), boolean(c != NULL));
    if (h) {
        fprintf(out,",\"ac_present\":%s,\"battery_present\":%s,\"status_hex\":\"07%02x%02x\"",
                boolean(h->status & 4), boolean(h->status & 8), h->status & 255, h->status >> 8);
    }
    if (c) {
        static const char *const names[24] = {
            [3]="rated_mah", [10]="ac_input_hz_raw", [11]="ac_input_v_raw",
            [12]="solar_input_w", [13]="nominal_w_raw", [17]="usb_a_output_w",
            [18]="usb_c_output_w", [23]="charge_time_word_raw"
        };
        if (has(c,4)) fprintf(out,",\"station_c\":%u", c->station_c);
        for (unsigned i = 0; i < 24; ++i)
            if (names[i] && has(c,i))
                field(out,",",names[i],c->value[i],i == 11 || i == 12 || i == 17 || i == 18);
    }
    fputs("}},\"online\":true}\n",out);
    return fflush(out) || ferror(out);
}

#ifndef READER_TEST
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <signal.h>
#include <stdlib.h>
#include <strings.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

static volatile sig_atomic_t stopped;

static void stop(int sig) {
    (void)sig;
    stopped = 1;
}

static int64_t millis(void) {
    struct timespec t;
    if (clock_gettime(CLOCK_MONOTONIC, &t)) {
        stopped = 1;
        return 0;
    }
    return (int64_t)t.tv_sec*1000 + t.tv_nsec/1000000;
}

static bool attr(int dir, const char *file, char buf[128]) {
    int fd = openat(dir, file, O_RDONLY | O_NOFOLLOW);
    if (fd < 0) return false;
    ssize_t n = read(fd, buf, 128);
    close(fd);
    if (n < 1 || n >= 128) return false;
    if (buf[n-1] == '\n') --n;
    buf[n] = 0;
    return true;
}

static bool equals(int dir, const char *file, const char *want) {
    char buf[128];
    return attr(dir, file, buf) && !strcasecmp(buf, want);
}

static bool station(int dir) {
    char product[128];
    return equals(dir,"idVendor","3746") && equals(dir,"idProduct","ffff") &&
           attr(dir,"product",product) && strcasestr(product,"DELTA3 MAX PLUS") &&
           equals(dir,"authorized","1");
}

static int find_station(void) {
    DIR *bus = opendir("/sys/bus/usb/devices");
    if (!bus) return -1;
    int found = -1;
    struct dirent *entry;
    while ((entry = readdir(bus))) {
        if (entry->d_name[0] == '.' || strchr(entry->d_name, ':')) continue;
        int d = openat(dirfd(bus), entry->d_name, O_DIRECTORY | O_RDONLY);
        if (d < 0) continue;
        if (!station(d)) {
            close(d);
            continue;
        }
        if (found >= 0) {
            close(d);
            close(found);
            found = -1;
            break;
        }
        found = d;
    }
    closedir(bus);
    return found;
}

static int find_interface(int dev, const char *num, const char *class) {
    int fd = openat(dev, ".", O_DIRECTORY | O_RDONLY);
    if (fd < 0) return -1;
    DIR *dir = fdopendir(fd);
    if (!dir) { close(fd); return -1; }
    struct dirent *entry;
    int found = -1;
    while ((entry = readdir(dir))) {
        if (!strchr(entry->d_name, ':')) continue;
        int d = openat(dev,entry->d_name,O_DIRECTORY | O_RDONLY | O_NOFOLLOW);
        if (d < 0) continue;
        if (equals(d,"bInterfaceNumber",num) && equals(d,"bInterfaceClass",class)) {
            found = d;
            break;
        }
        close(d);
    }
    closedir(dir);
    return found;
}

static bool same_node(int sys, int fd) {
    char buf[128];
    unsigned maj, min;
    struct stat st;
    return attr(sys,"dev",buf) && sscanf(buf,"%u:%u",&maj,&min) == 2 &&
           !fstat(fd,&st) && S_ISCHR(st.st_mode) && st.st_rdev == makedev(maj,min);
}

static int get(int fd, byte type, byte request, uint16_t value, uint16_t length, byte *buf) {
    if (stopped) return -1;
    struct usbdevfs_ctrltransfer t = {type,request,value,0,length,1000,buf};
    return ioctl(fd,USBDEVFS_CONTROL,&t);
}

static bool read_hid(int fd, struct hid *result) {
    byte buf[512], status[3], soc[2], runtime[3];
    unsigned iface = 0;
    if (get(fd,0x80,6,0x0100,18,buf) != 18 || le16(buf+8) != 0x3746 || le16(buf+10) != 0xffff ||
        ioctl(fd,USBDEVFS_CLAIMINTERFACE,&iface)) return false;
    /* Exact 403-byte USB HID layout observed on this model. */
    static const byte expected[]={
        0x05,0x84,0x09,0x04,0xa1,0x01,0x05,0x84,0x09,0x1e,0xa1,0x84,0x09,0x44,0x85,0x01,
        0x75,0x10,0x95,0x01,0x27,0xff,0xff,0x00,0x00,0x66,0x21,0xd1,0x55,0x07,0xb1,0x83,
        0xc0,0x09,0x24,0xa1,0x02,0x75,0x08,0x95,0x01,0x15,0x00,0x26,0xff,0x00,0x05,0x85,
        0x85,0x06,0x09,0x8b,0xb1,0x23,0x85,0x1f,0x09,0x89,0x79,0x04,0xb1,0x23,0x85,0x20,
        0x09,0x8f,0x79,0x05,0xb1,0x23,0x85,0x16,0x09,0x2c,0xb1,0x23,0x85,0x10,0x09,0x8d,
        0x26,0x64,0x00,0xb1,0x22,0x85,0x18,0x09,0x8e,0xb1,0x23,0x85,0x0e,0x09,0x67,0xb1,
        0x83,0x85,0x17,0x09,0x83,0xb1,0x83,0x85,0x0c,0x09,0x66,0x81,0xa3,0x09,0x66,0xb1,
        0xa3,0x85,0x0f,0x09,0x8c,0xb1,0xa2,0x85,0x11,0x09,0x29,0xb1,0xa2,0x85,0x09,0x09,
        0x85,0x75,0x10,0x27,0xff,0xff,0x00,0x00,0xb1,0xa3,0x85,0x1a,0x09,0x6a,0x27,0xff,
        0xff,0x00,0x00,0x66,0x01,0x10,0x55,0x00,0xb1,0xa3,0x85,0x1c,0x09,0x69,0x81,0xa3,
        0x09,0x69,0xb1,0xa3,0x85,0x0d,0x09,0x68,0x81,0xa3,0x09,0x68,0xb1,0xa3,0x85,0x08,
        0x09,0x2a,0x75,0x10,0x27,0x64,0x05,0x00,0x00,0x16,0x78,0x00,0x81,0x22,0x09,0x2a,
        0xb1,0xa2,0x05,0x84,0x85,0x12,0x09,0x57,0x16,0x00,0x80,0x27,0xff,0x7f,0x00,0x00,
        0xb1,0xa2,0x85,0x13,0x09,0x55,0xb1,0xa2,0x85,0x0a,0x09,0x40,0x15,0x00,0x27,0xff,
        0xff,0x00,0x00,0x67,0x21,0xd1,0xf0,0x00,0x55,0x05,0xb1,0x23,0x85,0x0b,0x09,0x30,
        0x81,0xa3,0x09,0x30,0xb1,0xa3,0x85,0x14,0x09,0x5a,0x75,0x08,0x15,0x01,0x25,0x03,
        0x65,0x00,0x55,0x00,0x81,0x22,0x09,0x5a,0xb1,0xa2,0x09,0x02,0xa1,0x02,0x85,0x07,
        0x05,0x85,0x09,0x44,0x75,0x01,0x15,0x00,0x25,0x01,0x81,0xa3,0x09,0x44,0xb1,0xa3,
        0x09,0x45,0x81,0xa3,0x09,0x45,0xb1,0xa3,0x09,0xd0,0x81,0xa3,0x09,0xd0,0xb1,0xa3,
        0x09,0xd1,0x81,0xa3,0x09,0xd1,0xb1,0xa3,0x09,0x42,0x81,0xa3,0x09,0x42,0xb1,0xa3,
        0x09,0x43,0x81,0xa2,0x09,0x43,0xb1,0xa2,0x09,0x4b,0x81,0xa3,0x09,0x4b,0xb1,0xa3,
        0x09,0xdb,0x81,0xa3,0x09,0xdb,0xb1,0xa3,0x09,0x46,0x81,0xa3,0x09,0x46,0xb1,0xa3,
        0x09,0x47,0x81,0xa3,0x09,0x47,0xb1,0xa3,0x05,0x84,0x09,0x68,0x81,0xa2,0x09,0x68,
        0xb1,0xa2,0x09,0x69,0x81,0xa3,0x09,0x69,0xb1,0xa3,0x09,0x73,0x81,0xa3,0x09,0x73,
        0xb1,0xa3,0x09,0x65,0x81,0xa3,0x09,0x65,0xb1,0xa3,0x95,0x02,0x81,0x01,0xb1,0x01,
        0xc0,0xc0,0xc0,
    };
    if (get(fd,0x81,6,0x2200,sizeof buf,buf) != sizeof expected ||
        memcmp(buf,expected,sizeof expected) ||
        get(fd,0xa1,1,0x0307,3,status) != 3 || status[0] != 7) return false;
    bool got_soc = (status[1] & 8) && get(fd,0xa1,1,0x030c,2,soc) == 2;
    bool got_runtime = (status[1] & 8) && (status[1] & 3) == 2 &&
                       get(fd,0xa1,1,0x030d,3,runtime) == 3;
    return parse_hid(result,status,got_soc ? soc : NULL,got_runtime ? runtime : NULL);
}

static bool hid_sample(int dev, int iface, struct hid *result) {
    struct stat st;
    if (iface < 0 || !fstatat(iface,"driver",&st,AT_SYMLINK_NOFOLLOW) || errno != ENOENT)
        return false;
    char buf[128], path[64];
    unsigned bus, node;
    if (!attr(dev,"busnum",buf) || sscanf(buf,"%u",&bus) != 1 ||
        !attr(dev,"devnum",buf) || sscanf(buf,"%u",&node) != 1) return false;
    snprintf(path,sizeof path,"/dev/bus/usb/%03u/%03u",bus,node);
    /* Linux requires write access for usbfs ioctls. All transfers are IN. */
    int fd = open(path,O_RDWR | O_NOFOLLOW);
    if (fd < 0) return false;
    bool ok = same_node(dev,fd) && station(dev) && read_hid(fd,result);
    close(fd); /* release claim, never force a detach */
    return ok;
}

static bool decimal(const char *s) {
    return *s && !s[strspn(s,"0123456789")];
}

/* TIOCEXCL alone does not detect pre-existing opens. Check for other users
 * both before opening and after locking, including aliases of this same tty. */
static bool unused(dev_t tty) {
    DIR *proc = opendir("/proc");
    if (!proc) return false;
    bool ok = true;
    struct dirent *pid;
    while (ok && (pid = readdir(proc))) {
        if (!decimal(pid->d_name) || atoi(pid->d_name) == getpid()) continue;
        char path[64];
        if (strlen(pid->d_name) > 16) { ok = false; break; }
        snprintf(path,sizeof path,"/proc/%.16s/fd",pid->d_name);
        DIR *fds = opendir(path);
        if (!fds) {
            ok = errno == ENOENT || errno == ESRCH;
            continue;
        }
        struct dirent *entry;
        while ((entry = readdir(fds))) {
            if (!decimal(entry->d_name)) continue;
            struct stat st;
            if (!fstatat(dirfd(fds),entry->d_name,&st,0) && S_ISCHR(st.st_mode) &&
                st.st_rdev == tty) {
                ok = false;
                break;
            }
        }
        closedir(fds);
    }
    closedir(proc);
    return ok && !stopped;
}

static bool exchange(int fd, struct cdc *values) {
    struct stream stream = {0};
    int64_t now = millis(), deadline = now + 3000;
    uint32_t seq = (uint32_t)now;
    if (!(seq & 255)) ++seq;
    byte cmd[20], buf[256];
    query(cmd,seq);
    if (stopped || write(fd,cmd,sizeof cmd) != sizeof cmd) return false;
    struct pollfd p = {fd,POLLIN,0};
    for (int bytes = 0; bytes < 16384; ) {
        int64_t left = deadline - millis();
        if (stopped || left <= 0 || poll(&p,1,(int)left) != 1 || p.revents != POLLIN)
            return false;
        ssize_t n = read(fd,buf,sizeof buf);
        if (n < 1) return false;
        bytes += (int)n;
        for (ssize_t i = 0; i < n; ++i)
            if (feed(&stream,values,buf[i],seq)) return true;
    }
    return false;
}

static bool sample_locked(int fd, struct cdc *result) {
    struct termios saved = {0}, check = {0};
    if (tcgetattr(fd,&saved)) return false;
    struct termios raw = saved;
    raw.c_iflag = raw.c_oflag = raw.c_lflag = 0;
    raw.c_cflag = B115200 | CS8 | CREAD | CLOCAL;
    raw.c_cc[VMIN] = 1;
    raw.c_cc[VTIME] = 0;
    bool ok = !tcsetattr(fd,TCSANOW,&raw) && exchange(fd,result);
    int rc;
    do rc = tcsetattr(fd,TCSANOW,&saved); while (rc < 0 && errno == EINTR);
    return !rc && !tcgetattr(fd,&check) && !memcmp(&saved,&check,sizeof saved) && ok;
}

static bool tty_sample(int dev, int tty, const char *name, struct cdc *result) {
    char path[64];
    snprintf(path,sizeof path,"/dev/%.24s",name);
    struct stat st;
    if (lstat(path,&st) || !S_ISCHR(st.st_mode) || !unused(st.st_rdev)) return false;
    int fd = open(path,O_RDWR | O_NOCTTY | O_NONBLOCK | O_NOFOLLOW);
    if (fd < 0) return false;
    bool ok = false;
    if (same_node(tty,fd) && !flock(fd,LOCK_EX | LOCK_NB) && !ioctl(fd,TIOCEXCL,NULL)) {
        ok = unused(st.st_rdev) && same_node(tty,fd) && station(dev) && sample_locked(fd,result);
        if (ioctl(fd,TIOCNXCL,NULL)) ok = false;
    }
    close(fd);
    return ok;
}

static bool cdc_sample(int dev, int iface, struct cdc *result) {
    char link[256], name[25] = {0};
    if (iface < 0) return false;
    ssize_t n = readlinkat(iface,"driver",link,sizeof link);
    if (n < 1 || n >= (ssize_t)sizeof link) return false;
    link[n] = 0;
    const char *base = strrchr(link,'/');
    if (!base || strcmp(base+1,"cdc_acm")) return false;
    int dir = openat(iface,"tty",O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    if (dir < 0) return false;
    DIR *entries = fdopendir(dir);
    if (!entries) { close(dir); return false; }
    struct dirent *entry;
    while ((entry = readdir(entries))) {
        const char *s = entry->d_name;
        if (strncmp(s,"ttyACM",6) || !decimal(s+6)) continue;
        if (*name || strlen(s) >= sizeof name) {
            *name = 0;
            break;
        }
        strcpy(name,s);
    }
    int tty = *name ? openat(dir,name,O_RDONLY | O_DIRECTORY | O_NOFOLLOW) : -1;
    closedir(entries);
    if (tty < 0) return false;
    bool ok = tty_sample(dev,tty,name,result);
    close(tty);
    return ok;
}

int main(int argc, char **argv) {
    (void)argv;
    if (argc != 1) return 2;
    struct sigaction action = { .sa_handler = stop };
    sigemptyset(&action.sa_mask);
    if (sigaction(SIGTERM,&action,NULL) || sigaction(SIGINT,&action,NULL) ||
        sigaction(SIGHUP,&action,NULL) || sigaction(SIGALRM,&action,NULL)) return 1;
    alarm(10);
    int dev = find_station();
    if (dev < 0) return 1;
    struct hid h;
    struct cdc c;
    int hid = find_interface(dev,"00","03");
    bool hid_ok = hid_sample(dev,hid,&h);
    if (hid >= 0) close(hid);
    int cdc = find_interface(dev,"01","02");
    bool cdc_ok = !stopped && cdc_sample(dev,cdc,&c);
    if (cdc >= 0) close(cdc);
    close(dev);
    alarm(0);
    if (stopped) return 1;
    return emit(stdout,hid_ok ? &h : NULL, cdc_ok ? &c : NULL);
}
#endif
