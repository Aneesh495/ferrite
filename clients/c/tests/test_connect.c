#include "ferrite.h"
#include <stdio.h>

int main(void) {
    static const int invalid[] = {-1, 0, 65536, 65537};
    static const int valid[] = {1, 8086, 65535};

    for (size_t i = 0; i < sizeof(invalid) / sizeof(invalid[0]); ++i) {
        ferrite_client_t* client = ferrite_connect("127.0.0.1", invalid[i]);
        if (client != NULL) {
            fprintf(stderr, "accepted invalid port %d\n", invalid[i]);
            ferrite_disconnect(client);
            return 1;
        }
    }
    for (size_t i = 0; i < sizeof(valid) / sizeof(valid[0]); ++i) {
        ferrite_client_t* client = ferrite_connect("127.0.0.1", valid[i]);
        if (client == NULL) {
            fprintf(stderr, "rejected valid port %d\n", valid[i]);
            return 1;
        }
        ferrite_disconnect(client);
    }
    return 0;
}
