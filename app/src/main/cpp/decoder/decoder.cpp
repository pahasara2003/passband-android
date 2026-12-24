#include "decoder.h"
#include <atomic>
#include <cmath>
#include <condition_variable>
#include <deque>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <thread>
#include <unistd.h>
#include "common/ccsds/ccsds_aos/demuxer.h"
#include "common/ccsds/ccsds_aos/vcdu.h"
#include "core/config.h"
#include "core/live_pipeline.h"
#include "common/tracking/tle.h"
#include "funcube.h"
#include "init.h"
#include "logger.h"
#include "meteor/lrpt_msumr_reader.h"
#include "modules/demod/module_demod_base.h"

extern std::string android_plugins_dir;

namespace
{
    constexpr int BLOCK = 16384;                 // bytes handed to the engine at a time
    constexpr size_t QUEUE_BYTES = 8 << 20;      // about four seconds at 1 MS/s
    std::mutex session;                          // guards live
    std::unique_ptr<satdump::LivePipeline> live;
    satdump::Pipeline current;
    nlohmann::json params;
    std::string out_dir;
    std::shared_ptr<dsp::stream<complex_t>> stream;
    ctpl::thread_pool pool(8);

    std::mutex q_mtx;
    std::condition_variable q_cv;
    std::deque<std::vector<uint8_t>> queue;
    size_t queued = 0;
    uint64_t dropped = 0;
    bool open = false;
    std::thread feeder;
    std::atomic<double> offset_hz{0};

    // Moves the signal to 0 Hz, so Doppler can be followed without retuning the dongle.
    void feed_engine(double rate)
    {
        double phase = 0, hz = offset_hz;
        for (;;)
        {
            std::vector<uint8_t> b;
            {
                std::unique_lock<std::mutex> l(q_mtx);
                q_cv.wait(l, [] { return !open || !queue.empty(); });
                if (queue.empty())
                    return;
                b = std::move(queue.front());
                queue.pop_front();
                queued -= b.size();
            }
            q_cv.notify_all();
            hz += (offset_hz - hz) * .01; // Doppler updates come once a second: glide, so the demodulator never sees a jump
            const double w = -2 * M_PI * hz / rate;
            const complex_t step(cosf(w), sinf(w));
            complex_t osc(cos(phase), sin(phase));
            const int n = b.size() / 2;
            for (int i = 0; i < n; i++)
            {
                stream->writeBuf[i] = complex_t((b[2 * i] - 127.5f) / 127.5f, (b[2 * i + 1] - 127.5f) / 127.5f) * osc;
                osc = osc * step;
            }
            phase = fmod(phase + w * n, 2 * M_PI);
            if (!stream->swap(n))
                return;
        }
    }

    // ---- Meteor picture while it arrives: follows the frame file, as Passband does (live_image.cpp)
    constexpr int W = 1568, MAX_SCANS = 1400;
    struct Picture
    {
        meteor::msumr::lrpt::MSUMRReader reader{true};
        ccsds::ccsds_aos::Demuxer demux{882, true};
        std::ifstream in;
        std::string file;
        int lines = 0;
    };
    std::unique_ptr<Picture> pic;

    bool choose(const std::string &id, const std::string &out, double started)
    {
        auto p = satdump::getPipelineFromName(id);
        if (!p)
            return false;
        current = *p;
        out_dir = out;
        params = nlohmann::json::object();
        for (auto &[k, v] : current.editable_parameters.items())
            if (v.contains("value"))
                params[k] = v["value"];
        params["start_timestamp"] = started;
        return true;
    }

    // Turns what the live part of the pipeline wrote into images and telemetry.
    void build(const std::string &input)
    {
        std::error_code e;
        if (input.empty() || std::filesystem::file_size(input, e) == 0 || e)
            return;
        try
        {
            current.run(input, out_dir, params, current.steps[current.live_cfg.normal_live.back().first].level_name);
        }
        catch (std::exception &x)
        {
            logger->error("Processing failed: " + std::string(x.what()));
        }
    }

    struct Peek : demod::BaseDemodModule // the constellation is a protected member
    {
        static widgets::ConstellationViewer &of(demod::BaseDemodModule &m) { return m.*(&Peek::constellation); }
    };
}

namespace decoder
{
    void init(const std::string &dir, const std::string &plugins)
    {
        if (chdir(dir.c_str())) // SatDump looks for its resources in the working directory
            return;
        // The engine crashes on a library that is not one of its plugins, so show it only those.
        namespace fs = std::filesystem;
        fs::remove_all("plugins");
        fs::create_directory("plugins");
        for (auto &f : fs::directory_iterator(plugins))
        {
            const std::string name = f.path().filename();
            if (name.find("_support.so") != std::string::npos || name == "libsimd_neon.so")
                fs::create_symlink(f.path(), "plugins/" + name);
        }
        android_plugins_dir = dir + "/plugins";
        initLogger();
        satdump::tle_do_update_on_init = false;
        funcube::register_module();
        satdump::initSatdump();
        funcube::register_pipeline();
    }

    std::string pipelines()
    {
        nlohmann::json r = nlohmann::json::array();
        for (auto &p : satdump::pipelines)
        {
            if (!p.live)
                continue;
            nlohmann::json f = nlohmann::json::array();
            for (auto &[label, hz] : p.preset.frequencies)
                f.push_back({{"label", label}, {"hz", hz}});
            double symbols = 0;
            for (auto &step : p.steps)
                for (auto &m : step.modules)
                    if (!symbols && m.parameters.contains("symbolrate"))
                        symbols = m.parameters["symbolrate"];
            r.push_back({{"id", p.name}, {"symbols", symbols}, {"name", p.readable_name}, {"frequencies", f}});
        }
        return r.dump();
    }

    std::string start(const std::string &id, long samplerate, double offset, const std::string &out)
    {
        std::lock_guard<std::mutex> g(session);
        if (live)
            return "Already decoding";
        if (!choose(id, out, time(0)))
            return "Unknown signal type";
        std::filesystem::create_directories(out);
        params["samplerate"] = samplerate;
        params["baseband_format"] = "cf32";
        params["buffer_size"] = dsp::STREAM_BUFFER_SIZE;
        stream = std::make_shared<dsp::stream<complex_t>>();
        try
        {
            auto l = std::make_unique<satdump::LivePipeline>(current, params, out_dir);
            l->start(stream, pool);
            live = std::move(l);
        }
        catch (std::exception &e)
        {
            return e.what();
        }
        offset_hz = offset;
        pic = std::make_unique<Picture>();
        {
            std::lock_guard<std::mutex> l(q_mtx);
            queue.clear();
            queued = dropped = 0;
            open = true;
        }
        feeder = std::thread(feed_engine, (double)samplerate);
        return "";
    }

    void set_offset(double hz) { offset_hz = hz; }

    void feed(const uint8_t *iq, int bytes, bool wait)
    {
        for (int at = 0; at < bytes; at += BLOCK)
        {
            const int n = std::min(BLOCK, bytes - at);
            std::unique_lock<std::mutex> l(q_mtx);
            if (wait)
                q_cv.wait(l, [] { return !open || queued < QUEUE_BYTES / 8; });
            if (!open)
                return;
            if (queued + n > QUEUE_BYTES)
            {
                dropped += n;
                continue;
            }
            queue.emplace_back(iq + at, iq + at + n);
            queued += n;
            l.unlock();
            q_cv.notify_all();
        }
    }

    void update_orbits()
    {
        auto &url = satdump::config::main_cfg["tle_settings"]["url_template"];
        if (url == "http://www.celestrak.org/NORAD/elements/gp.php?CATNR=%NORAD%")
            url = "https://celestrak.org/NORAD/elements/gp.php?CATNR=%NORAD%&FORMAT=tle";
        satdump::autoUpdateTLE(satdump::user_path + "/satdump_tles.txt");
    }

    std::string status()
    {
        std::lock_guard<std::mutex> g(session);
        nlohmann::json r = nlohmann::json::object();
        if (live)
        {
            for (auto &m : live->modules)
                for (auto &[k, v] : m->module_stats.items())
                    r[k] = v;
            std::error_code e;
            auto files = live->getOutputFiles();
            auto size = files.empty() ? 0 : std::filesystem::file_size(files[0], e);
            r["bytes"] = e ? 0 : size;
        }
        std::lock_guard<std::mutex> l(q_mtx);
        r["dropped"] = dropped;
        return r.dump(-1, ' ', false, nlohmann::json::error_handler_t::replace);
    }

    int constellation(float *iq, int max)
    {
        std::lock_guard<std::mutex> g(session);
        auto *m = live && !live->modules.empty() ? dynamic_cast<demod::BaseDemodModule *>(live->modules[0].get()) : nullptr;
        if (!m)
            return 0;
        const int n = std::min(max, CONST_SIZE);
        memcpy(iq, &Peek::of(*m), n * sizeof(complex_t)); // the sample buffer comes first in the viewer
        return n;
    }

    bool picture(std::vector<uint32_t> &px, int rows, int &filled)
    {
        std::lock_guard<std::mutex> g(session);
        filled = 0;
        if (!live || !pic || current.name.find("lrpt") == std::string::npos)
            return false;
        if (!pic->in.is_open())
        {
            auto files = live->getOutputFiles();
            if (files.empty())
                return false;
            pic->in.open(files[0], std::ios::binary);
            if (!pic->in.is_open())
                return false;
        }
        bool got = false;
        uint8_t cadu[1024];
        for (;;)
        {
            auto at = pic->in.tellg();
            if (!pic->in.read((char *)cadu, sizeof cadu)) // half a frame so far: come back for it
            {
                pic->in.clear();
                pic->in.seekg(at);
                break;
            }
            if (ccsds::ccsds_aos::parseVCDU(cadu).vcid != 5)
                continue;
            for (auto &pkt : pic->demux.work(cadu))
                pic->reader.work(pkt);
            got = true;
        }
        if (!got)
            return false;

        int first[6], last[6], off[6], common = 0, from = INT32_MAX, to = 0;
        bool on[6];
        for (int i = 0; i < 6; i++)
        {
            auto r = pic->reader.correlateChannels(i, i);
            first[i] = r[0], last[i] = r[1], off[i] = r[2];
            on[i] = off[i] > 0 && first[i] <= last[i] && last[i] < MAX_SCANS;
            if (on[i])
                common = std::max(common, off[i]);
        }
        for (int i = 0; i < 6; i++)
            if (on[i])
            {
                from = std::min(from, first[i] - (common - off[i]));
                to = std::max(to, last[i] - (common - off[i]));
            }
        from = std::max(from, 0);
        if (from >= to)
            return false;
        pic->lines = (to - from) * 8;
        from = std::max(from, to - (rows * 2 + 7) / 8);

        // Red, green, blue: 2-2-1 by day, else whichever channel is on the air
        int rgb[3];
        if (on[0] && on[1])
            rgb[0] = rgb[1] = 1, rgb[2] = 0;
        else
        {
            int one = 0;
            for (int i = 5; i >= 0; i--)
                if (on[i])
                    one = i;
            rgb[0] = rgb[1] = rgb[2] = one;
        }
        const int h = std::min(rows, (to - from) * 4), skip = (to - from) * 4 - h;
        px.assign((size_t)PICTURE_WIDTH * h, 0xff000000);
        for (int k = 0; k < 3; k++)
        {
            auto img = pic->reader.getChannel(rgb[k], 0, from, to, common);
            const uint8_t *p = (const uint8_t *)img.raw_data();
            // Spread the used brightness range over 0..255; black means missing
            size_t hist[256] = {}, n = 0, a = 0;
            for (size_t i = 0; i < img.size(); i += 7)
                if (p[i])
                    hist[p[i]]++, n++;
            int lo = 1, hi = 255;
            for (; lo < 254 && (a += hist[lo]) < n / 100; lo++)
                ;
            a = 0;
            for (; hi > lo + 1 && (a += hist[hi]) < n / 200; hi--)
                ;
            for (int y = 0; y < h; y++)
                for (int x = 0; x < PICTURE_WIDTH; x++)
                {
                    size_t i = (size_t)(y + skip) * 2 * W + x * 2;
                    if (i < img.size() && p[i])
                        px[(size_t)y * PICTURE_WIDTH + x] |= (uint32_t)std::clamp((p[i] - lo) * 255 / std::max(hi - lo, 24), 0, 255) << (16 - 8 * k);
                }
        }
        filled = h;
        return h > 0;
    }

    void finish()
    {
        {
            std::lock_guard<std::mutex> l(q_mtx);
            open = false;
        }
        q_cv.notify_all();
        std::string input;
        {
            std::lock_guard<std::mutex> g(session);
            if (!live)
                return;
            // Drain what was received; the engine still reads while the feeder empties the queue.
            feeder.join();
            live->stop();
            auto files = live->getOutputFiles();
            if (!files.empty())
                input = files[0];
            live.reset();
            pic.reset();
        }
        build(input);
    }

    void rebuild(const std::string &id, const std::string &input, double started)
    {
        std::lock_guard<std::mutex> g(session);
        if (!live && choose(id, std::filesystem::path(input).parent_path(), started))
            build(input);
    }
}
