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

static void capture(char json[2048], const struct hid *h, const struct cdc *c) {
    FILE *file = tmpfile();
    assert(file);
    assert(!emit(file,h,c));
    rewind(file);
    assert(fgets(json,2048,file) && strchr(json,'\n'));
    assert(fgetc(file) == EOF && !ferror(file));
    assert(!fclose(file));
}

static void partial_hid(const struct cdc *c) {
    struct hid h;
    char json[2048];
    const byte ac_discharge[] = {7,14,0}, no_ac[] = {7,10,0}, no_battery[] = {7,4,0};
    const byte wrong_status[] = {8,14,0}, wrong_soc[] = {11,50}, wrong_runtime[] = {12,1,0};
    const byte soc[] = {12,63}, runtime[] = {13,86,1}, invalid_soc[] = {12,101};
    const byte too_long[] = {13,0x61,0x27}, limit[] = {13,0x60,0x27};
    const byte zero_soc[] = {12,0}, zero_runtime[] = {13,0,0};

    assert(!parse_hid(&h,NULL,soc,runtime));
    assert(!parse_hid(&h,wrong_status,soc,runtime));
    capture(json,NULL,c);
    assert(strstr(json,"\"hid_ok\":false,\"cdc_ok\":true") && !strstr(json,"ac_present"));

    assert(parse_hid(&h,ac_discharge,NULL,runtime));
    assert(!h.soc_valid && h.runtime_valid && h.minutes == 342);
    capture(json,&h,NULL);
    assert(strstr(json,"\"metrics\":{\"battery_direction\":1,\"discharge_remaining_min\":342}"));
    assert(strstr(json,"\"hid_ok\":true,\"cdc_ok\":false,\"ac_present\":true"));

    assert(parse_hid(&h,no_ac,soc,NULL));
    assert(h.soc_valid && !h.runtime_valid);
    capture(json,&h,c);
    assert(strstr(json,"\"battery_soc_pct\":63,\"battery_direction\":1,\"output_total_w\":177"));
    assert(strstr(json,"\"ac_present\":false") && !strstr(json,"discharge_remaining_min"));

    assert(parse_hid(&h,ac_discharge,wrong_soc,limit));
    assert(!h.soc_valid && h.runtime_valid && h.minutes == 10080);
    assert(parse_hid(&h,ac_discharge,soc,wrong_runtime));
    assert(h.soc_valid && !h.runtime_valid);
    assert(parse_hid(&h,ac_discharge,invalid_soc,too_long));
    assert(!h.soc_valid && !h.runtime_valid);
    capture(json,&h,NULL);
    assert(strstr(json,"\"metrics\":{\"battery_direction\":1}") && strstr(json,"\"ac_present\":true"));

    assert(parse_hid(&h,no_ac,zero_soc,zero_runtime));
    assert(h.soc_valid && h.runtime_valid);
    capture(json,&h,NULL);
    assert(strstr(json,"\"battery_soc_pct\":0,\"battery_direction\":1,\"discharge_remaining_min\":0"));
    assert(parse_hid(&h,no_ac,NULL,NULL));
    capture(json,&h,NULL);
    assert(strstr(json,"\"metrics\":{\"battery_direction\":1}") && strstr(json,"\"ac_present\":false"));

    assert(parse_hid(&h,no_battery,soc,runtime));
    capture(json,&h,NULL);
    assert(strstr(json,"\"metrics\":{},\"extra\":") && strstr(json,"\"ac_present\":true,\"battery_present\":false"));
    capture(json,&h,c);
    assert(strstr(json,"\"metrics\":{\"output_total_w\":177,") && !strstr(json,"battery_soc_pct"));
}

int main(void) {
    struct cdc c = {0};
    struct hid h;
    byte status[] = {7,10,0}, soc[] = {12,63}, runtime[] = {13,86,1};
    assert(parse_hid(&h,status,soc,runtime));
    assert(h.soc_valid && h.runtime_valid && h.soc == 63 && h.status == 10 && h.minutes == 342);
    for (int mode = 1; mode <= 6; ++mode) assert(!receive(&c,mode) && !c.seen);
    assert(receive(&c,0) && c.value[7] == 177000 && c.value[14] == 177000);
    assert(has(&c,8) && !c.value[8] && !has(&c,18));
    assert(emit(stdout,NULL,NULL) != 0);
    assert(!emit(stdout,&h,&c));
    assert(!emit(stdout,NULL,&c));
    h.status = 0x0f;
    assert(!emit(stdout,&h,NULL));
    partial_hid(&c);
    return 0;
}
