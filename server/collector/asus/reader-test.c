/* Offline parser checks. Build with zig cc -Os -o reader-test reader-test.c */
#define READER_TEST
#include "reader.c"
#undef NDEBUG
#include <assert.h>

static bool receive(struct cdc *c, int mode) {
    /* Synthetic envelope, tagged fields from the 2026-12-29 offline capture. */
    const byte tags[] = {
        4,0,4,27,28,0,0, 7,0,4,0,0,0x31,0x43, 8,0,4,0,0,0,0,
        9,0,4,0,0,0,0, 11,0,4,0xdb,0x8c,0x96,0x40,
        14,0,4,0,0,0x31,0xc3, 15,0,4,50,0,0,0, 17,0,4,0,0,0,0
    };
    byte cmd[20], frame[24+sizeof tags] = {0xaa,3,4+sizeof tags,0};
    uint32_t seq = 0x10203040;
    query(cmd,seq);
    assert(crc16(cmd,20) == 0 && cmd[16] == 0x66 && cmd[17] == 2);
    memcpy(frame+6,cmd+6,4);
    memcpy(frame+22,tags,sizeof tags);
    if (mode == 1) frame[9]++;
    if (mode == 2) frame[24] = 200;
    if (mode == 3) frame[29] = 8;
    if (mode == 4) frame[36] = 6;
    if (mode == 5) frame[35] = 0x7f, frame[34] = 0x80;
    for (unsigned i = 18; i < sizeof frame-2; i++) frame[i] ^= frame[6];
    unsigned crc = crc16(frame,sizeof frame-2);
    frame[sizeof frame-2] = (byte)crc;
    frame[sizeof frame-1] = (byte)(crc>>8);
    if (mode == 6) frame[30]++;
    struct stream stream = {0};
    byte noise[] = {0,0xaa,3,0xff,0xff,0xaa};
    for (unsigned i = 0; i < sizeof noise; i++) assert(!feed(&stream,c,noise[i],seq));
    for (unsigned i = 0; i < sizeof frame; i++)
        if (feed(&stream,c,frame[i],seq)) return true;
    return false;
}

int main(void) {
    struct cdc c = {0};
    struct hid h;
    byte status[] = {7,10,0}, soc[] = {12,63}, runtime[] = {13,86,1};
    assert(parse_hid(&h,status,soc,runtime));
    assert(h.soc == 63 && h.status == 10 && h.minutes == 342);
    for (int mode = 1; mode <= 6; ++mode) assert(!receive(&c,mode) && !c.seen);
    assert(receive(&c,0) && c.value[7] == 177000 && c.value[14] == 177000);
    assert(has(&c,8) && !c.value[8] && !has(&c,18));
    assert(emit(NULL,NULL) != 0);
    assert(!emit(&h,&c));
    assert(!emit(NULL,&c));
    h.status = 0x0f;
    assert(!emit(&h,NULL));
    soc[1] = 101;
    assert(!parse_hid(&h,status,soc,runtime));
    return 0;
}
