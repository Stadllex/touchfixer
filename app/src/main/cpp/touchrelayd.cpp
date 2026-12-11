#include <linux/input.h>
#include <linux/uinput.h>
#include <fcntl.h>
#include <unistd.h>
#include <dirent.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/select.h>
#include <csignal>
#include <cstring>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <algorithm>
#include <fstream>
#include <string>
#include <chrono>

static constexpr int MAX_SLOTS = 10;
static constexpr const char* DEFAULT_CONF_PATH = "/data/local/tmp/trelay.conf";

struct Config {
    float gain = 1.15f;
    float gain_x = 1.15f;
    float gain_y = 1.15f;
    float noise_cutoff = 2.0f;   // Отсечка шума
    float deadzone = 0.0f;       // Мёртвая зона (px)
    float predict_ms = 0.0f;     // Упреждение (мс)
    float axis_snap = 0.0f;      // Прилипание к осям (0..100)
    int snap_delay_ms = 0;       // Через сколько липнуть (мс)
    float straighten = 0.0f;     // Выпрямление линий (0..100)
    float knee = 15.0f;          // Порог ускорения
    float kaccel = 0.0f;         // Коэф. ускорения
    float punch = 0.0f;          // Резкий подхват при быстром движении
    float max_speed = 400.0f;    // Лимит шага за тик
    int palm_reject = 60;        // Отсев ладони (порог TOUCH_MAJOR / PRESSURE)
    int timeout_sec = 0;         // Автовыключение через N секунд (0 = без таймера)
};

struct SlotState {
    bool active = false;
    bool moved = false;
    bool has_last_raw = false;

    int raw_x = 0;
    int raw_y = 0;
    int prev_raw_x = 0;
    int prev_raw_y = 0;

    float out_x = 0.0f;
    float out_y = 0.0f;
    float vel_x = 0.0f;
    float vel_y = 0.0f;

    int touch_major = 0;
    int pressure = 0;

    long long down_time_ms = 0;
    long long last_time_ms = 0;
    bool dirty = false;
};

static volatile sig_atomic_t g_running = 1;
static volatile sig_atomic_t g_reload_conf = 0;

static Config g_cfg;
static SlotState g_slots[MAX_SLOTS];
static int g_current_slot = 0;

static void on_term_signal(int) {
    g_running = 0;
}

static void on_reload_signal(int) {
    g_reload_conf = 1;
}

static long long now_ms() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

static inline bool test_bit(const unsigned long* array, int bit) {
    return ((array[bit / (8 * sizeof(unsigned long))] >> (bit % (8 * sizeof(unsigned long)))) & 1UL) != 0;
}

static void load_config(const char* path) {
    std::ifstream in(path);
    if (!in.is_open()) {
        std::fprintf(stderr, "[trelayd] Config not found at %s, using defaults\n", path);
        return;
    }

    Config next = g_cfg;
    std::string key;
    float val;
    while (in >> key >> val) {
        if (key == "gain") next.gain = std::clamp(val, 0.1f, 10.0f);
        else if (key == "gain_x") next.gain_x = std::clamp(val, 0.1f, 10.0f);
        else if (key == "gain_y") next.gain_y = std::clamp(val, 0.1f, 10.0f);
        else if (key == "noise_cutoff") next.noise_cutoff = std::clamp(val, 0.0f, 50.0f);
        else if (key == "deadzone") next.deadzone = std::clamp(val, 0.0f, 200.0f);
        else if (key == "predict_ms") next.predict_ms = std::clamp(val, 0.0f, 100.0f);
        else if (key == "axis_snap") next.axis_snap = std::clamp(val, 0.0f, 100.0f);
        else if (key == "snap_delay_ms") next.snap_delay_ms = std::clamp((int)val, 0, 2000);
        else if (key == "straighten") next.straighten = std::clamp(val, 0.0f, 100.0f);
        else if (key == "knee") next.knee = std::clamp(val, 0.0f, 500.0f);
        else if (key == "kaccel") next.kaccel = std::clamp(val, 0.0f, 10.0f);
        else if (key == "punch") next.punch = std::clamp(val, 0.0f, 10.0f);
        else if (key == "max_speed") next.max_speed = std::clamp(val, 1.0f, 5000.0f);
        else if (key == "palm_reject") next.palm_reject = std::clamp((int)val, 0, 10000);
        else if (key == "timeout_sec") next.timeout_sec = std::clamp((int)val, 0, 86400);
    }

    g_cfg = next;
    std::fprintf(stderr, "[trelayd] Reloaded config: gain=%.2f x=%.2f y=%.2f timeout=%ds\n",
                 g_cfg.gain, g_cfg.gain_x, g_cfg.gain_y, g_cfg.timeout_sec);
}

static bool find_touchscreen_node(char* out_path, size_t out_size, char* out_name, size_t name_size) {
    DIR* dir = opendir("/dev/input");
    if (!dir) return false;

    struct dirent* ent;
    while ((ent = readdir(dir)) != nullptr) {
        if (std::strncmp(ent->d_name, "event", 5) != 0) continue;

        char path[256];
        std::snprintf(path, sizeof(path), "/dev/input/%s", ent->d_name);

        int fd = open(path, O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;

        char dev_name[128] = {0};
        if (ioctl(fd, EVIOCGNAME(sizeof(dev_name) - 1), dev_name) < 0) {
            std::snprintf(dev_name, sizeof(dev_name), "unknown");
        }

        if (std::strstr(dev_name, "uinput-touchrelay") != nullptr) {
            close(fd);
            continue;
        }

        unsigned long absbit[(ABS_MAX + 8 * sizeof(unsigned long) - 1) / (8 * sizeof(unsigned long))] = {0};
        bool ok = false;
        if (ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absbit)), absbit) >= 0) {
            bool has_x = test_bit(absbit, ABS_MT_POSITION_X);
            bool has_y = test_bit(absbit, ABS_MT_POSITION_Y);
            if (has_x && has_y) {
                ok = true;
            }
        }
        close(fd);

        if (ok) {
            std::snprintf(out_path, out_size, "%s", path);
            std::snprintf(out_name, name_size, "%s", dev_name);
            closedir(dir);
            return true;
        }
    }

    closedir(dir);
    return false;
}

static bool emit_event(int ufd, uint16_t type, uint16_t code, int32_t value) {
    struct input_event ev{};
    ev.type = type;
    ev.code = code;
    ev.value = value;
    ssize_t n = write(ufd, &ev, sizeof(ev));
    return n == (ssize_t)sizeof(ev);
}

static bool is_palm_touch(const SlotState& st) {
    if (g_cfg.palm_reject <= 0) return false;
    if (st.touch_major > g_cfg.palm_reject) return true;
    if (g_cfg.palm_reject > 20 && st.pressure > g_cfg.palm_reject * 4) return true;
    return false;
}

static void process_slot(int slot_idx, int max_x, int max_y, float& out_x_final, float& out_y_final) {
    SlotState& st = g_slots[slot_idx];
    const long long t = now_ms();
    const float dt = std::max(1.0f, static_cast<float>(t - st.last_time_ms));
    st.last_time_ms = t;

    if (!st.has_last_raw) {
        st.prev_raw_x = st.raw_x;
        st.prev_raw_y = st.raw_y;
        st.out_x = static_cast<float>(st.raw_x);
        st.out_y = static_cast<float>(st.raw_y);
        st.has_last_raw = true;
        out_x_final = st.out_x;
        out_y_final = st.out_y;
        return;
    }

    float dx = static_cast<float>(st.raw_x - st.prev_raw_x);
    float dy = static_cast<float>(st.raw_y - st.prev_raw_y);
    st.prev_raw_x = st.raw_x;
    st.prev_raw_y = st.raw_y;

    if (is_palm_touch(st)) {
        out_x_final = std::clamp(st.out_x, 0.0f, static_cast<float>(max_x));
        out_y_final = std::clamp(st.out_y, 0.0f, static_cast<float>(max_y));
        return;
    }

    const float dist = std::hypot(dx, dy);

    if (!st.moved) {
        if (dist < g_cfg.deadzone) {
            out_x_final = std::clamp(st.out_x, 0.0f, static_cast<float>(max_x));
            out_y_final = std::clamp(st.out_y, 0.0f, static_cast<float>(max_y));
            return;
        }
        st.moved = true;
    }

    if (g_cfg.noise_cutoff > 0.0f && dist < g_cfg.noise_cutoff) {
        const float ratio = std::clamp(dist / std::max(0.1f, g_cfg.noise_cutoff), 0.0f, 1.0f);
        const float scale = 0.2f + 0.8f * (ratio * ratio);
        dx *= scale;
        dy *= scale;
    }

    if ((t - st.down_time_ms) >= g_cfg.snap_delay_ms) {
        const float snap = g_cfg.axis_snap / 100.0f;
        if (snap > 0.0f && dist > 0.001f) {
            const float abs_dx = std::fabs(dx);
            const float abs_dy = std::fabs(dy);
            if (abs_dx > abs_dy * 2.2f) {
                dy *= (1.0f - snap);
            } else if (abs_dy > abs_dx * 2.2f) {
                dx *= (1.0f - snap);
            }
        }

        const float straight = g_cfg.straighten / 100.0f;
        if (straight > 0.0f) {
            const float pred_dx = st.vel_x * dt;
            const float pred_dy = st.vel_y * dt;
            dx = dx * (1.0f - straight * 0.5f) + pred_dx * (straight * 0.5f);
            dy = dy * (1.0f - straight * 0.5f) + pred_dy * (straight * 0.5f);
        }
    }

    const float speed_px_per_ms = dist / dt;
    const float knee_threshold = g_cfg.knee * 0.05f;
    float dyn_mult = 1.0f;

    if (speed_px_per_ms > knee_threshold) {
        const float excess = speed_px_per_ms - knee_threshold;
        dyn_mult += excess * g_cfg.kaccel;
        if (dist < 45.0f) {
            dyn_mult += g_cfg.punch;
        }
    }

    float step_x = dx * g_cfg.gain * g_cfg.gain_x * dyn_mult;
    float step_y = dy * g_cfg.gain * g_cfg.gain_y * dyn_mult;

    const float step_len = std::hypot(step_x, step_y);
    if (step_len > g_cfg.max_speed && step_len > 0.0001f) {
        const float clamp_scale = g_cfg.max_speed / step_len;
        step_x *= clamp_scale;
        step_y *= clamp_scale;
    }

    st.out_x = std::clamp(st.out_x + step_x, 0.0f, static_cast<float>(max_x));
    st.out_y = std::clamp(st.out_y + step_y, 0.0f, static_cast<float>(max_y));

    const float inst_vx = step_x / dt;
    const float inst_vy = step_y / dt;
    st.vel_x = 0.65f * st.vel_x + 0.35f * inst_vx;
    st.vel_y = 0.65f * st.vel_y + 0.35f * inst_vy;

    out_x_final = std::clamp(st.out_x + st.vel_x * g_cfg.predict_ms, 0.0f, static_cast<float>(max_x));
    out_y_final = std::clamp(st.out_y + st.vel_y * g_cfg.predict_ms, 0.0f, static_cast<float>(max_y));
}

int main(int argc, char** argv) {
    const char* conf_path = (argc > 1 && argv[1][0] != '\0') ? argv[1] : DEFAULT_CONF_PATH;
    load_config(conf_path);

    std::signal(SIGINT, on_term_signal);
    std::signal(SIGTERM, on_term_signal);
    std::signal(SIGUSR1, on_reload_signal);

    char dev_path[256] = "/dev/input/event3";
    char dev_name[128] = "default";
    if (!find_touchscreen_node(dev_path, sizeof(dev_path), dev_name, sizeof(dev_name))) {
        std::fprintf(stderr, "[trelayd] Auto-detect failed, fallback to %s\n", dev_path);
    } else {
        std::fprintf(stderr, "[trelayd] Found touchscreen: %s (%s)\n", dev_path, dev_name);
    }

    int rfd = open(dev_path, O_RDONLY);
    if (rfd < 0) {
        std::perror("[trelayd] Failed to open input device");
        return 1;
    }

    struct input_absinfo abs_x{};
    struct input_absinfo abs_y{};
    if (ioctl(rfd, EVIOCGABS(ABS_MT_POSITION_X), &abs_x) < 0 || abs_x.maximum <= 0) {
        abs_x.minimum = 0;
        abs_x.maximum = 1080;
    }
    if (ioctl(rfd, EVIOCGABS(ABS_MT_POSITION_Y), &abs_y) < 0 || abs_y.maximum <= 0) {
        abs_y.minimum = 0;
        abs_y.maximum = 2400;
    }

    int ufd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (ufd < 0) {
        std::perror("[trelayd] Failed to open /dev/uinput");
        close(rfd);
        return 1;
    }

    ioctl(ufd, UI_SET_EVBIT, EV_ABS);
    ioctl(ufd, UI_SET_EVBIT, EV_KEY);
    ioctl(ufd, UI_SET_EVBIT, EV_SYN);
    ioctl(ufd, UI_SET_KEYBIT, BTN_TOUCH);
    ioctl(ufd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);

    const int abs_codes[] = {
        ABS_MT_SLOT,
        ABS_MT_TRACKING_ID,
        ABS_MT_POSITION_X,
        ABS_MT_POSITION_Y,
        ABS_MT_TOUCH_MAJOR,
        ABS_MT_PRESSURE
    };
    for (int code : abs_codes) {
        ioctl(ufd, UI_SET_ABSBIT, code);
    }

    struct uinput_abs_setup setup{};
    setup.code = ABS_MT_SLOT;
    setup.absinfo.minimum = 0;
    setup.absinfo.maximum = MAX_SLOTS - 1;
    ioctl(ufd, UI_ABS_SETUP, &setup);

    setup = {};
    setup.code = ABS_MT_TRACKING_ID;
    setup.absinfo.minimum = -1;
    setup.absinfo.maximum = 65535;
    ioctl(ufd, UI_ABS_SETUP, &setup);

    setup = {};
    setup.code = ABS_MT_POSITION_X;
    setup.absinfo = abs_x;
    ioctl(ufd, UI_ABS_SETUP, &setup);

    setup = {};
    setup.code = ABS_MT_POSITION_Y;
    setup.absinfo = abs_y;
    ioctl(ufd, UI_ABS_SETUP, &setup);

    setup = {};
    setup.code = ABS_MT_TOUCH_MAJOR;
    setup.absinfo.minimum = 0;
    setup.absinfo.maximum = 1000;
    ioctl(ufd, UI_ABS_SETUP, &setup);

    setup = {};
    setup.code = ABS_MT_PRESSURE;
    setup.absinfo.minimum = 0;
    setup.absinfo.maximum = 1000;
    ioctl(ufd, UI_ABS_SETUP, &setup);

    struct uinput_setup usetup{};
    usetup.id.bustype = BUS_VIRTUAL;
    usetup.id.vendor = 0x18d1;
    usetup.id.product = 0x5452;
    usetup.id.version = 4;
    std::snprintf(usetup.name, UINPUT_MAX_NAME_SIZE, "uinput-touchrelay TouchScreen");
    ioctl(ufd, UI_DEV_SETUP, &usetup);
    ioctl(ufd, UI_DEV_CREATE);

    usleep(150000);

    bool grabbed = false;
    if (ioctl(rfd, EVIOCGRAB, 1) == 0) {
        grabbed = true;
        std::fprintf(stderr, "[trelayd] Grabbed %s exclusively\n", dev_path);
    } else {
        std::perror("[trelayd] EVIOCGRAB warning");
    }

    long long start_time_ms = now_ms();
    struct input_event ev{};
    while (g_running) {
        if (g_reload_conf) {
            g_reload_conf = 0;
            load_config(conf_path);
            start_time_ms = now_ms();
        }

        if (g_cfg.timeout_sec > 0) {
            long long elapsed_ms = now_ms() - start_time_ms;
            if (elapsed_ms >= static_cast<long long>(g_cfg.timeout_sec) * 1000LL) {
                std::fprintf(stderr, "[trelayd] Watchdog timeout (%ds) reached, exiting safely\n", g_cfg.timeout_sec);
                break;
            }
        }

        fd_set rfds;
        FD_ZERO(&rfds);
        FD_SET(rfd, &rfds);
        struct timeval tv{};
        tv.tv_sec = 0;
        tv.tv_usec = 250000; // 250 мс шаг проверки таймера даже без касаний

        int sel = select(rfd + 1, &rfds, nullptr, nullptr, &tv);
        if (sel < 0) {
            if (errno == EINTR) continue;
            std::perror("[trelayd] Select error");
            break;
        }
        if (sel == 0) {
            continue;
        }

        ssize_t n = read(rfd, &ev, sizeof(ev));
        if (n < 0) {
            if (errno == EINTR) continue;
            std::perror("[trelayd] Read error");
            break;
        }
        if (n != (ssize_t)sizeof(ev)) continue;

        if (ev.type == EV_ABS) {
            switch (ev.code) {
                case ABS_MT_SLOT:
                    g_current_slot = std::clamp(ev.value, 0, MAX_SLOTS - 1);
                    emit_event(ufd, EV_ABS, ABS_MT_SLOT, g_current_slot);
                    break;

                case ABS_MT_TRACKING_ID: {
                    SlotState& st = g_slots[g_current_slot];
                    if (ev.value >= 0) {
                        const long long t = now_ms();
                        st = SlotState{};
                        st.active = true;
                        st.down_time_ms = t;
                        st.last_time_ms = t;
                    } else {
                        st.active = false;
                        st.dirty = false;
                        st.has_last_raw = false;
                    }
                    emit_event(ufd, EV_ABS, ABS_MT_TRACKING_ID, ev.value);
                    break;
                }

                case ABS_MT_POSITION_X:
                    g_slots[g_current_slot].raw_x = ev.value;
                    g_slots[g_current_slot].dirty = true;
                    break;

                case ABS_MT_POSITION_Y:
                    g_slots[g_current_slot].raw_y = ev.value;
                    g_slots[g_current_slot].dirty = true;
                    break;

                case ABS_MT_TOUCH_MAJOR:
                    g_slots[g_current_slot].touch_major = ev.value;
                    emit_event(ufd, EV_ABS, ABS_MT_TOUCH_MAJOR, ev.value);
                    break;

                case ABS_MT_PRESSURE:
                    g_slots[g_current_slot].pressure = ev.value;
                    emit_event(ufd, EV_ABS, ABS_MT_PRESSURE, ev.value);
                    break;

                default:
                    emit_event(ufd, EV_ABS, ev.code, ev.value);
                    break;
            }
        } else if (ev.type == EV_KEY) {
            emit_event(ufd, EV_KEY, ev.code, ev.value);
        } else if (ev.type == EV_SYN && ev.code == SYN_REPORT) {
            for (int i = 0; i < MAX_SLOTS; ++i) {
                if (g_slots[i].dirty && g_slots[i].active) {
                    float fx = 0.0f;
                    float fy = 0.0f;
                    process_slot(i, abs_x.maximum, abs_y.maximum, fx, fy);

                    emit_event(ufd, EV_ABS, ABS_MT_SLOT, i);
                    emit_event(ufd, EV_ABS, ABS_MT_POSITION_X, static_cast<int>(std::lround(fx)));
                    emit_event(ufd, EV_ABS, ABS_MT_POSITION_Y, static_cast<int>(std::lround(fy)));
                    g_slots[i].dirty = false;
                }
            }
            emit_event(ufd, EV_SYN, SYN_REPORT, 0);
        }
    }

    if (grabbed) {
        ioctl(rfd, EVIOCGRAB, 0);
    }
    ioctl(ufd, UI_DEV_DESTROY);
    close(ufd);
    close(rfd);
    std::fprintf(stderr, "[trelayd] Clean exit\n");
    return 0;
}
