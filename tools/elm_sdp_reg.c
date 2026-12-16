/* elm_sdp_reg.c – registriert einen SPP-SDP-Eintrag für den lokalen Adapter,
 * damit Android createRfcommSocketToServiceRecord() den Emulator findet
 * (der Record entspricht sdptool add_sp). Bau:
 *   gcc -O2 -o tools/.cache/elm_sdp_reg tools/elm_sdp_reg.c -lbluetooth
 * Aufruf: elm_sdp_reg <Kanal> [AdapterMAC]   – ohne MAC: BDADDR_LOCAL.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <bluetooth/bluetooth.h>
#include <bluetooth/sdp.h>
#include <bluetooth/sdp_lib.h>

// Die UUID-Konstanten (SERIAL_PORT_SVCLASS_ID, SERIAL_PORT_PROFILE_ID, L2CAP_UUID 0x0100,
// RFCOMM_UUID 0x0003, PUBLIC_BROWSE_GROUP) kommen aus <bluetooth/sdp.h> – nicht neu definieren,
// sonst überschreibt man die richtigen Werte (Stand 16.12.2026: war ein Fehler).

int main(int argc, char **argv) {
    int channel = argc > 1 ? atoi(argv[1]) : 3;
    if (channel < 1 || channel > 30) { fprintf(stderr, "Kanal 1..30\n"); return 2; }
    bdaddr_t iface;
    if (argc > 2) {
        if (str2ba(argv[2], &iface) != 0) { fprintf(stderr, "MAC unreadbar: %s\n", argv[2]); return 2; }
    } else {
        bacpy(&iface, BDADDR_LOCAL);
    }

    sdp_session_t *session = sdp_connect(BDADDR_ANY, BDADDR_LOCAL, 0);
    if (!session) { perror("sdp_connect"); return 1; }

    sdp_record_t record;
    memset(&record, 0, sizeof(record));
    record.handle = 0x0001;

    uuid_t root, sp_uuid, l2cap, rfcomm;
    sdp_list_t *svclass, *browse, *apseq, *proto[2];
    sdp_profile_desc_t profile;
    uint8_t u8 = (uint8_t)channel;
    sdp_data_t *channel_data;

    sdp_uuid16_create(&root, PUBLIC_BROWSE_GROUP);
    browse = sdp_list_append(NULL, &root);
    sdp_set_browse_groups(&record, browse);

    sdp_uuid16_create(&sp_uuid, SERIAL_PORT_SVCLASS_ID);
    svclass = sdp_list_append(NULL, &sp_uuid);
    sdp_set_service_classes(&record, svclass);

    sdp_uuid16_create(&profile.uuid, SERIAL_PORT_PROFILE_ID);
    profile.version = 0x0100;
    sdp_list_t *profiles = sdp_list_append(NULL, &profile);
    sdp_set_profile_descs(&record, profiles);

    sdp_uuid16_create(&l2cap, L2CAP_UUID);
    proto[0] = sdp_list_append(NULL, &l2cap);
    apseq = sdp_list_append(NULL, proto[0]);

    sdp_uuid16_create(&rfcomm, RFCOMM_UUID);
    proto[1] = sdp_list_append(NULL, &rfcomm);
    channel_data = sdp_data_alloc(SDP_UINT8, &u8);
    proto[1] = sdp_list_append(proto[1], channel_data);
    apseq = sdp_list_append(apseq, proto[1]);
    sdp_set_access_protos(&record, apseq);

    sdp_set_service_id(&record, sp_uuid);
    sdp_set_service_ttl(&record, 0xffff);
    sdp_set_service_avail(&record, 0xff);

    int ret = sdp_device_record_register(session, &iface, &record, SDP_RECORD_PERSIST);
    if (ret < 0) { perror("sdp_device_record_register"); return 1; }
    printf("SPP-Record auf Kanal %d registriert (%s)\n", channel, argc > 2 ? argv[2] : "BDADDR_LOCAL");
    sdp_close(session);
    return 0;
}
