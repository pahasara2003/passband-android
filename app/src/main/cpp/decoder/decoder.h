// Live satellite decoding with SatDump's engine, fed with the dongle's unsigned 8-bit IQ.
#pragma once
#include <cstdint>
#include <string>
#include <vector>

namespace decoder
{
    // dir holds satdump_cfg.json, pipelines/ and resources/; plugins is the app's native library folder.
    void init(const std::string &dir, const std::string &plugins);
    std::string pipelines(); // JSON list of everything that can be decoded live

    // offset: Hz from the tuner centre to the signal. Returns an error, or nothing.
    std::string start(const std::string &pipeline, long samplerate, double offset, const std::string &out);
    void set_offset(double hz);
    // wait: let a file reader block instead of dropping samples
    void feed(const uint8_t *iq, int bytes, bool wait);
    void update_orbits(); // for map overlays; only downloads when the saved ones are old
    std::string status(); // JSON
    int constellation(float *iq, int max); // number of points
    // Newest rows of the Meteor picture at half size, as ARGB; false when nothing has changed.
    constexpr int PICTURE_WIDTH = 784;
    bool picture(std::vector<uint32_t> &px, int rows, int &filled);
    // Ends the stream, then builds images. Blocks for as long as that takes.
    void finish();
    // Builds the images of a pass whose decode never got to finish(). started: Unix time.
    void rebuild(const std::string &pipeline, const std::string &input, double started);
}
