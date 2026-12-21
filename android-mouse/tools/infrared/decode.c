/* 离线码库生成器的桥接函数。IRext 的全局解码器只在生成时单线程调用。 */
#include <stdint.h>
#include <string.h>
#include "ir_decode.h"

int decode(unsigned char *data, int length, int category, int sub, int key,
           int power, int mode, int temp, int speed, int swing, uint16_t *out) {
    if (length < 1 || length > 65535) return 0;
    t_remote_ac_status state;
    memset(&state, 0, sizeof(state));
    state.ac_power = power;
    state.ac_mode = mode;
    state.ac_temp = temp;
    state.ac_wind_speed = speed;
    state.ac_wind_dir = swing;
    int n = ir_decode_combo(category, sub, data, length, key, out, &state);
    return n > USER_DATA_SIZE ? 0 : n;
}
