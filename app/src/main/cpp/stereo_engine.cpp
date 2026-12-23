#include <jni.h>
#include <android/log.h>
#include <opencv2/core.hpp>
#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/features2d.hpp>
#include <opencv2/calib3d.hpp>
#include <opencv2/video/tracking.hpp>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "BeamProNative", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "BeamProNative", __VA_ARGS__)

namespace {

struct RectifyGeom {
    bool valid = false;
    double theta = 0.0;
    double sy = 1.0;
    double dyNorm = 0.0;
    double dxMinNorm = 0.0;
    double dxMaxNorm = 0.06;
};

struct StereoSession {
    int previewW = 0;
    int previewH = 0;
    int fullW = 0;
    int fullH = 0;
    RectifyGeom geom;

    cv::Mat origL;          // BGR8 preview
    cv::Mat rectR;          // BGR8 color-matched rectified preview
    cv::Mat fusedPreview;   // BGR8 Laplacian-fused + CA-cleaned preview
    cv::Mat polishedPreview;// BGR8 Mertens HDR + Color Profile preview

    cv::Mat dispSgbmRaw;    // CV_32F at sgbm resolution
    cv::Mat validSgbmRaw;   // CV_32F [0..1] at sgbm resolution
    float sgbmScale = 1.0f;

    cv::Mat dispSgbmFull;   // CV_32F at preview resolution
    cv::Mat validFull;      // CV_32F at preview resolution
    cv::Mat dispAiFused;    // CV_32F at preview resolution (SGBM + DA2 residual fused!)
    bool hasAiDepth = false;
};

float computePercentile(const cv::Mat& mat32f, float p, const cv::Mat* mask = nullptr) {
    std::vector<float> vals;
    const int total = mat32f.rows * mat32f.cols;
    const int step = std::max(1, total / 8192);
    vals.reserve(8192);
    const float* ptr = mat32f.ptr<float>();
    const float* mptr = mask ? mask->ptr<float>() : nullptr;
    for (int i = 0; i < total; i += step) {
        if (!mptr || mptr[i] > 0.5f) {
            float v = ptr[i];
            if (std::isfinite(v)) vals.push_back(v);
        }
    }
    if (vals.empty()) return 0.0f;
    size_t idx = static_cast<size_t>(std::clamp(p, 0.0f, 1.0f) * static_cast<float>(vals.size() - 1));
    std::nth_element(vals.begin(), vals.begin() + idx, vals.end());
    return vals[idx];
}

// He et al. Fast RGB Guided Filter (guide: CV_32FC3 [0..1], src: CV_32FC1)
cv::Mat fastGuidedFilterRgb(const cv::Mat& guideRgb, const cv::Mat& src, int radius, float eps, int subsample) {
    const int h = src.rows;
    const int w = src.cols;
    const int sh = std::max(1, h / subsample);
    const int sw = std::max(1, w / subsample);
    const int r = std::max(1, radius / subsample);
    const cv::Size ksize(2 * r + 1, 2 * r + 1);

    cv::Mat I, p;
    if (subsample > 1) {
        cv::resize(guideRgb, I, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
        cv::resize(src, p, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
    } else {
        I = guideRgb;
        p = src;
    }

    std::vector<cv::Mat> ch(3);
    cv::split(I, ch);
    cv::Mat& I0 = ch[0];
    cv::Mat& I1 = ch[1];
    cv::Mat& I2 = ch[2];

    cv::Mat mI0, mI1, mI2, mp;
    cv::boxFilter(I0, mI0, CV_32F, ksize);
    cv::boxFilter(I1, mI1, CV_32F, ksize);
    cv::boxFilter(I2, mI2, CV_32F, ksize);
    cv::boxFilter(p, mp, CV_32F, ksize);

    cv::Mat cov0, cov1, cov2;
    cv::boxFilter(I0.mul(p), cov0, CV_32F, ksize); cov0 -= mI0.mul(mp);
    cv::boxFilter(I1.mul(p), cov1, CV_32F, ksize); cov1 -= mI1.mul(mp);
    cv::boxFilter(I2.mul(p), cov2, CV_32F, ksize); cov2 -= mI2.mul(mp);

    cv::Mat v00, v01, v02, v11, v12, v22;
    cv::boxFilter(I0.mul(I0), v00, CV_32F, ksize); v00 = v00 - mI0.mul(mI0) + eps;
    cv::boxFilter(I0.mul(I1), v01, CV_32F, ksize); v01 = v01 - mI0.mul(mI1);
    cv::boxFilter(I0.mul(I2), v02, CV_32F, ksize); v02 = v02 - mI0.mul(mI2);
    cv::boxFilter(I1.mul(I1), v11, CV_32F, ksize); v11 = v11 - mI1.mul(mI1) + eps;
    cv::boxFilter(I1.mul(I2), v12, CV_32F, ksize); v12 = v12 - mI1.mul(mI2);
    cv::boxFilter(I2.mul(I2), v22, CV_32F, ksize); v22 = v22 - mI2.mul(mI2) + eps;

    cv::Mat inv00 = v11.mul(v22) - v12.mul(v12);
    cv::Mat inv01 = v02.mul(v12) - v01.mul(v22);
    cv::Mat inv02 = v01.mul(v12) - v02.mul(v11);
    cv::Mat inv11 = v00.mul(v22) - v02.mul(v02);
    cv::Mat inv12 = v02.mul(v01) - v00.mul(v12);
    cv::Mat inv22 = v00.mul(v11) - v01.mul(v01);

    cv::Mat det = v00.mul(inv00) + v01.mul(inv01) + v02.mul(inv02) + 1e-12f;
    cv::Mat a0 = (inv00.mul(cov0) + inv01.mul(cov1) + inv02.mul(cov2)) / det;
    cv::Mat a1 = (inv01.mul(cov0) + inv11.mul(cov1) + inv12.mul(cov2)) / det;
    cv::Mat a2 = (inv02.mul(cov0) + inv12.mul(cov1) + inv22.mul(cov2)) / det;
    cv::Mat b = mp - a0.mul(mI0) - a1.mul(mI1) - a2.mul(mI2);

    cv::Mat ma0, ma1, ma2, mb;
    cv::boxFilter(a0, ma0, CV_32F, ksize);
    cv::boxFilter(a1, ma1, CV_32F, ksize);
    cv::boxFilter(a2, ma2, CV_32F, ksize);
    cv::boxFilter(b, mb, CV_32F, ksize);

    if (subsample > 1) {
        cv::resize(ma0, ma0, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
        cv::resize(ma1, ma1, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
        cv::resize(ma2, ma2, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
        cv::resize(mb, mb, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
    }

    std::vector<cv::Mat> gch(3);
    cv::split(guideRgb, gch);
    return ma0.mul(gch[0]) + ma1.mul(gch[1]) + ma2.mul(gch[2]) + mb;
}

cv::Mat colorMatchFastLut(const cv::Mat& L, const cv::Mat& R) {
    cv::Mat Ls, Rs;
    cv::resize(L, Ls, cv::Size(480, 360), 0, 0, cv::INTER_AREA);
    cv::resize(R, Rs, cv::Size(480, 360), 0, 0, cv::INTER_AREA);
    cv::Scalar mL, sL, mR, sR;
    cv::meanStdDev(Ls, mL, sL);
    cv::meanStdDev(Rs, mR, sR);

    std::vector<cv::Mat> chR(3);
    cv::split(R, chR);
    for (int c = 0; c < 3; ++c) {
        double gain = std::clamp((sL[c] + 1e-4) / (sR[c] + 1e-4), 0.85, 1.18);
        cv::Mat lut(1, 256, CV_8U);
        uint8_t* lp = lut.ptr<uint8_t>();
        for (int i = 0; i < 256; ++i) {
            double v = (i - mR[c]) * gain + mL[c];
            lp[i] = static_cast<uint8_t>(std::clamp(std::round(v), 0.0, 255.0));
        }
        cv::LUT(chR[c], lut, chR[c]);
    }
    cv::Mat out;
    cv::merge(chR, out);
    return out;
}

cv::Mat fineRectifyAndColorMatch(const cv::Mat& L, const cv::Mat& R, RectifyGeom& geom, bool solveGeom) {
    const int h = L.rows;
    const int w = L.cols;

    if (solveGeom || !geom.valid) {
        double scale = std::min(1.0, 960.0 / static_cast<double>(w));
        cv::Mat Ls, Rs, gL, gR;
        cv::resize(L, Ls, cv::Size(static_cast<int>(w * scale), static_cast<int>(h * scale)), 0, 0, cv::INTER_AREA);
        cv::resize(R, Rs, cv::Size(static_cast<int>(w * scale), static_cast<int>(h * scale)), 0, 0, cv::INTER_AREA);
        cv::cvtColor(Ls, gL, cv::COLOR_BGR2GRAY);
        cv::cvtColor(Rs, gR, cv::COLOR_BGR2GRAY);

        // ORB (fast on ARM NEON!) with 2500 features
        auto orb = cv::ORB::create(2500);
        std::vector<cv::KeyPoint> kpL, kpR;
        cv::Mat desL, desR;
        orb->detectAndCompute(gL, cv::noArray(), kpL, desL);
        orb->detectAndCompute(gR, cv::noArray(), kpR, desR);

        geom = RectifyGeom{};
        geom.valid = true;

        if (!desL.empty() && !desR.empty() && kpL.size() > 30 && kpR.size() > 30) {
            cv::BFMatcher bf(cv::NORM_HAMMING);
            std::vector<std::vector<cv::DMatch>> matches;
            bf.knnMatch(desL, desR, matches, 2);

            std::vector<cv::Point2f> ptsL, ptsR;
            for (const auto& mn : matches) {
                if (mn.size() == 2 && mn[0].distance < 0.74f * mn[1].distance) {
                    ptsL.push_back(kpL[mn[0].queryIdx].pt);
                    ptsR.push_back(kpR[mn[0].trainIdx].pt);
                }
            }

            if (ptsL.size() >= 20) {
                std::vector<uchar> inlierMask;
                cv::findFundamentalMat(ptsL, ptsR, cv::FM_RANSAC, 1.8, 0.99, inlierMask);

                std::vector<cv::Point2d> pL, pR;
                for (size_t i = 0; i < inlierMask.size(); ++i) {
                    if (inlierMask[i]) {
                        pL.emplace_back(ptsL[i].x / scale, ptsL[i].y / scale);
                        pR.emplace_back(ptsR[i].x / scale, ptsR[i].y / scale);
                    }
                }

                if (pL.size() >= 15) {
                    double cx = w * 0.5, cy = h * 0.5;
                    int n = static_cast<int>(pL.size());
                    cv::Mat A(n, 3, CV_64F), yv(n, 1, CV_64F);
                    for (int i = 0; i < n; ++i) {
                        A.at<double>(i, 0) = pR[i].x - cx;
                        A.at<double>(i, 1) = pR[i].y - cy;
                        A.at<double>(i, 2) = 1.0;
                        yv.at<double>(i, 0) = pL[i].y - pR[i].y;
                    }
                    std::vector<double> wts(n, 1.0);
                    cv::Mat params = cv::Mat::zeros(3, 1, CV_64F);
                    for (int it = 0; it < 5; ++it) {
                        cv::Mat Aw(n, 3, CV_64F), yw(n, 1, CV_64F);
                        for (int i = 0; i < n; ++i) {
                            double wt = std::sqrt(wts[i]);
                            Aw.at<double>(i, 0) = A.at<double>(i, 0) * wt;
                            Aw.at<double>(i, 1) = A.at<double>(i, 1) * wt;
                            Aw.at<double>(i, 2) = A.at<double>(i, 2) * wt;
                            yw.at<double>(i, 0) = yv.at<double>(i, 0) * wt;
                        }
                        cv::solve(Aw, yw, params, cv::DECOMP_SVD);
                        for (int i = 0; i < n; ++i) {
                            double pred = A.at<double>(i, 0) * params.at<double>(0)
                                        + A.at<double>(i, 1) * params.at<double>(1)
                                        + params.at<double>(2);
                            double r = std::abs(pred - yv.at<double>(i, 0));
                            wts[i] = 1.0 / std::max(1.0, r / 0.5);
                        }
                    }

                    double theta = std::clamp(params.at<double>(0), -0.05, 0.05);
                    double sy = std::clamp(1.0 + params.at<double>(1), 0.97, 1.03);
                    double dy = std::clamp(params.at<double>(2), -h * 0.03, h * 0.03);
                    geom.theta = theta;
                    geom.sy = sy;
                    geom.dyNorm = dy / static_cast<double>(h);

                    double c = std::cos(theta), s = std::sin(theta);
                    std::vector<float> dxs;
                    dxs.reserve(n);
                    for (int i = 0; i < n; ++i) {
                        double rxW = c * (pR[i].x - cx) - s * (pR[i].y - cy) + cx;
                        dxs.push_back(static_cast<float>(pL[i].x - rxW));
                    }
                    std::sort(dxs.begin(), dxs.end());
                    float dLo = dxs[static_cast<size_t>(dxs.size() * 0.01)];
                    float dHi = dxs[static_cast<size_t>(dxs.size() * 0.99)];
                    geom.dxMinNorm = dLo / static_cast<double>(w);
                    geom.dxMaxNorm = std::max(0.02, dHi / static_cast<double>(w));
                }
            }
        }
    }

    double cx = w * 0.5, cy = h * 0.5;
    double c = std::cos(geom.theta), s = std::sin(geom.theta);
    double dy = geom.dyNorm * h;
    cv::Mat M = (cv::Mat_<double>(2, 3) <<
        c, -s, cx - c * cx + s * cy,
        s * geom.sy, c * geom.sy, cy - s * geom.sy * cx - c * geom.sy * cy + dy);

    cv::Mat Rrect;
    cv::warpAffine(R, Rrect, M, cv::Size(w, h), cv::INTER_LINEAR, cv::BORDER_REPLICATE);
    return colorMatchFastLut(L, Rrect);
}

cv::Mat fillDisparityBackground(const cv::Mat& disp, const cv::Mat& validMask) {
    const int h = disp.rows, w = disp.cols;
    cv::Mat lf = disp.clone(), rf = disp.clone();
    cv::Mat lv = validMask.clone(), rv = validMask.clone();

    for (int y = 0; y < h; ++y) {
        float* lfp = lf.ptr<float>(y);
        uint8_t* lvp = lv.ptr<uint8_t>(y);
        for (int x = 1; x < w; ++x) {
            if (!lvp[x] && lvp[x - 1]) {
                lfp[x] = lfp[x - 1];
                lvp[x] = 1;
            }
        }
        float* rfp = rf.ptr<float>(y);
        uint8_t* rvp = rv.ptr<uint8_t>(y);
        for (int x = w - 2; x >= 0; --x) {
            if (!rvp[x] && rvp[x + 1]) {
                rfp[x] = rfp[x + 1];
                rvp[x] = 1;
            }
        }
    }

    cv::Mat validF;
    validMask.convertTo(validF, CV_32F, 1.0 / 255.0);
    float fallback = computePercentile(disp, 0.5f, &validF);

    cv::Mat out = disp.clone();
    for (int y = 0; y < h; ++y) {
        const uint8_t* vp = validMask.ptr<uint8_t>(y);
        const uint8_t* lvp = lv.ptr<uint8_t>(y);
        const uint8_t* rvp = rv.ptr<uint8_t>(y);
        const float* lfp = lf.ptr<float>(y);
        const float* rfp = rf.ptr<float>(y);
        float* op = out.ptr<float>(y);
        for (int x = 0; x < w; ++x) {
            if (!vp[x]) {
                if (lvp[x] && rvp[x]) op[x] = std::min(lfp[x], rfp[x]);
                else if (lvp[x]) op[x] = lfp[x];
                else if (rvp[x]) op[x] = rfp[x];
                else op[x] = fallback;
            }
        }
    }
    return out;
}

void computeSgbm(StereoSession& s, int procW = 720) {
    const int h = s.origL.rows, w = s.origL.cols;
    float scale = static_cast<float>(procW) / static_cast<float>(w);
    int procH = static_cast<int>(std::round(h * scale));

    cv::Mat Ls, Rs, gL, gR;
    cv::resize(s.origL, Ls, cv::Size(procW, procH), 0, 0, cv::INTER_AREA);
    cv::resize(s.rectR, Rs, cv::Size(procW, procH), 0, 0, cv::INTER_AREA);
    cv::cvtColor(Ls, gL, cv::COLOR_BGR2GRAY);
    cv::cvtColor(Rs, gR, cv::COLOR_BGR2GRAY);

    auto clahe = cv::createCLAHE(2.0, cv::Size(8, 8));
    clahe->apply(gL, gL);
    clahe->apply(gR, gR);

    double dxMin = s.geom.dxMinNorm * w;
    double dxMax = s.geom.dxMaxNorm * w;
    int minD = std::clamp(static_cast<int>(std::floor((dxMin * scale) / 16.0)) * 16 - 16, -32, 0);
    int maxD = static_cast<int>(std::ceil((dxMax * scale) / 16.0)) * 16 + 32;
    int numD = std::clamp(static_cast<int>(std::ceil((maxD - minD) / 16.0)) * 16, 64, 224);

    auto makeSgbm = [&]() {
        int block = 5;
        return cv::StereoSGBM::create(
            minD, numD, block,
            8 * block * block, 32 * block * block,
            1, 10, 8, 100, 2,
            cv::StereoSGBM::MODE_SGBM_3WAY
        );
    };

    cv::Mat d16L, d16R, gLf, gRf;
    makeSgbm()->compute(gL, gR, d16L);
    cv::flip(gL, gLf, 1);
    cv::flip(gR, gRf, 1);
    makeSgbm()->compute(gRf, gLf, d16R);
    cv::flip(d16R, d16R, 1);

    cv::Mat dispL, dispR;
    d16L.convertTo(dispL, CV_32F, 1.0 / 16.0);
    d16R.convertTo(dispR, CV_32F, 1.0 / 16.0);

    cv::Mat validMask(procH, procW, CV_8U, cv::Scalar(0));
    for (int y = 0; y < procH; ++y) {
        const float* lp = dispL.ptr<float>(y);
        const float* rp = dispR.ptr<float>(y);
        uint8_t* vp = validMask.ptr<uint8_t>(y);
        for (int x = 0; x < procW; ++x) {
            float d = lp[x];
            if (d <= minD + 0.5f) continue;
            int rx = std::clamp(static_cast<int>(std::round(x - d)), 0, procW - 1);
            float dr = rp[rx];
            if (dr > minD + 0.5f && std::abs(d - dr) <= 1.8f) {
                vp[x] = 255;
            }
        }
    }

    s.dispSgbmRaw = dispL;
    validMask.convertTo(s.validSgbmRaw, CV_32F, 1.0 / 255.0);
    s.sgbmScale = scale;

    cv::Mat filled = fillDisparityBackground(dispL, validMask);
    cv::medianBlur(filled, filled, 5);

    cv::Mat dispUp, validUp;
    cv::resize(filled, dispUp, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
    dispUp /= scale;
    cv::resize(s.validSgbmRaw, validUp, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);

    cv::Mat guide;
    s.origL.convertTo(guide, CV_32FC3, 1.0 / 255.0);
    s.dispSgbmFull = fastGuidedFilterRgb(guide, dispUp, 18, 3e-4f, 4);
    s.validFull = validUp;
}

cv::Mat weightedLocalAffineAlign(const cv::Mat& mono, const cv::Mat& stereo, const cv::Mat& valid) {
    const int h = mono.rows, w = mono.cols;
    std::vector<float> mv, sv;
    mv.reserve(8192);
    sv.reserve(8192);
    int total = h * w;
    int step = std::max(1, total / 8192);
    const float* mp = mono.ptr<float>();
    const float* sp = stereo.ptr<float>();
    const float* vp = valid.ptr<float>();
    for (int i = 0; i < total; i += step) {
        if (vp[i] > 0.5f) {
            mv.push_back(mp[i]);
            sv.push_back(sp[i]);
        }
    }

    float aGlob = 20.0f, bGlob = 0.0f;
    float sSpan = 20.0f;
    if (mv.size() > 50) {
        std::vector<float> sSorted = sv;
        std::sort(sSorted.begin(), sSorted.end());
        sSpan = std::max(8.0f, sSorted[static_cast<size_t>(sSorted.size() * 0.98)] - sSorted[static_cast<size_t>(sSorted.size() * 0.02)]);

        std::vector<double> wts(mv.size(), 1.0);
        for (int it = 0; it < 5; ++it) {
            double s1 = 0, sm = 0, ss = 0, smm = 0, sms = 0;
            for (size_t i = 0; i < mv.size(); ++i) {
                double wt = wts[i];
                double m = mv[i], s = sv[i];
                s1 += wt; sm += wt * m; ss += wt * s; smm += wt * m * m; sms += wt * m * s;
            }
            double det = s1 * smm - sm * sm + 1e-9;
            aGlob = static_cast<float>(std::max(0.1, (s1 * sms - sm * ss) / det));
            bGlob = static_cast<float>((ss - aGlob * sm) / std::max(1e-9, s1));
            for (size_t i = 0; i < mv.size(); ++i) {
                double r = std::abs(aGlob * mv[i] + bGlob - sv[i]);
                wts[i] = 1.0 / std::max(1.0, r / 3.0);
            }
        }
    }

    cv::Mat globalPred = mono * aGlob + bGlob;
    cv::Mat diff = (stereo - globalPred) / (0.30f * sSpan);
    cv::Mat inlierW;
    cv::exp(-(diff.mul(diff)), inlierW);
    inlierW = inlierW.mul(valid);

    int sh = std::max(1, h / 2), sw = std::max(1, w / 2);
    cv::Mat M, S, W;
    cv::resize(mono, M, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
    cv::resize(stereo, S, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
    cv::resize(inlierW, W, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);

    auto blur = [](const cv::Mat& x) {
        cv::Mat y;
        cv::GaussianBlur(x, y, cv::Size(0, 0), 22.0, 22.0, cv::BORDER_REPLICATE);
        return y;
    };

    cv::Mat Sw = blur(W) + 1e-4f;
    cv::Mat Sm = blur(W.mul(M)) / Sw;
    cv::Mat Ss = blur(W.mul(S)) / Sw;
    cv::Mat Smm = blur(W.mul(M.mul(M))) / Sw - Sm.mul(Sm);
    cv::Mat Sms = blur(W.mul(M.mul(S))) / Sw - Sm.mul(Ss);

    const float reg = 0.04f;
    cv::Mat aLoc = (Sms + reg * aGlob) / (Smm + reg);
    cv::min(cv::max(aLoc, aGlob * 0.35f), aGlob * 2.2f, aLoc);
    cv::Mat bLoc = Ss - aLoc.mul(Sm);

    cv::Mat conf = cv::min(Sw / 0.12f, 1.0f);
    cv::Mat aField = conf.mul(aLoc) + (1.0f - conf) * aGlob;
    cv::Mat bField = conf.mul(bLoc) + (1.0f - conf) * bGlob;

    cv::Mat aUp, bUp;
    cv::resize(aField, aUp, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
    cv::resize(bField, bUp, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
    return aUp.mul(mono) + bUp;
}

cv::Mat fuseSgbmWithAi(const cv::Mat& Lbgr, const cv::Mat& dispSgbmRaw, const cv::Mat& validLrc, const cv::Mat& aiInvNorm, float sScale) {
    const int h = Lbgr.rows, w = Lbgr.cols;
    cv::Mat dispSgbm, valid, aiNorm;
    cv::resize(dispSgbmRaw, dispSgbm, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
    dispSgbm /= sScale;
    cv::resize(validLrc, valid, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
    cv::resize(aiInvNorm, aiNorm, cv::Size(w, h), 0, 0, cv::INTER_CUBIC);

    int sh = std::max(1, h / 2), sw = std::max(1, w / 2);
    cv::Mat aiS, sgS, vaS;
    cv::resize(aiNorm, aiS, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
    cv::resize(dispSgbm, sgS, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
    cv::resize(valid, vaS, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
    cv::Mat vaBin;
    cv::threshold(vaS, vaBin, 0.75, 1.0, cv::THRESH_BINARY);

    cv::Mat aiAlignedS = weightedLocalAffineAlign(aiS, sgS, vaBin);
    cv::Mat aiAligned;
    cv::resize(aiAlignedS, aiAligned, cv::Size(w, h), 0, 0, cv::INTER_CUBIC);

    cv::Mat gray, gx, gy, gradMag;
    cv::cvtColor(Lbgr, gray, cv::COLOR_BGR2GRAY);
    gray.convertTo(gray, CV_32F);
    cv::Sobel(gray, gx, CV_32F, 1, 0, 3);
    cv::Sobel(gray, gy, CV_32F, 0, 1, 3);
    cv::magnitude(gx, gy, gradMag);
    cv::GaussianBlur(gradMag, gradMag, cv::Size(9, 9), 2.5);
    cv::Mat texConf = cv::min(cv::max((gradMag - 4.0f) / 14.0f, 0.0f), 1.0f);

    cv::Mat validU8, validEroded;
    cv::threshold(valid, validU8, 0.75, 255.0, cv::THRESH_BINARY);
    validU8.convertTo(validU8, CV_8U);
    cv::erode(validU8, validU8, cv::getStructuringElement(cv::MORPH_ELLIPSE, cv::Size(5, 5)));
    validU8.convertTo(validEroded, CV_32F, 1.0 / 255.0);

    float p02 = computePercentile(dispSgbm, 0.02f, &validEroded);
    float p98 = computePercentile(dispSgbm, 0.98f, &validEroded);
    float dSpan = std::max(8.0f, p98 - p02);

    cv::Mat residual = dispSgbm - aiAligned;
    cv::Mat rNorm = residual / (0.45f * dSpan);
    cv::Mat r2 = rNorm.mul(rNorm);
    cv::Mat gate;
    cv::exp(-(r2.mul(r2)), gate);

    cv::Mat wSgbm = validEroded.mul(texConf).mul(gate);
    cv::Mat resClamped;
    cv::min(cv::max(residual, -0.40f * dSpan), 0.40f * dSpan, resClamped);

    cv::Mat guide;
    Lbgr.convertTo(guide, CV_32FC3, 1.0 / 255.0);
    cv::Mat num = fastGuidedFilterRgb(guide, wSgbm.mul(resClamped), 24, 2e-3f, 2);
    cv::Mat den = fastGuidedFilterRgb(guide, wSgbm, 24, 2e-3f, 2);
    // Critical: clamp guided filter overshoot >= 0 before dividing!
    cv::max(den, 0.0f, den);
    cv::Mat delta = num / (den + 0.12f);
    cv::min(cv::max(delta, -0.35f * dSpan), 0.35f * dSpan, delta);

    cv::Mat fused = aiAligned + delta;
    int finalSub = (std::max(h, w) >= 1600) ? 2 : 1;
    return fastGuidedFilterRgb(guide, fused, 6, 2e-5f, finalSub);
}

cv::Mat suppressLateralCa(const cv::Mat& bgr) {
    const int h = bgr.rows, w = bgr.cols;
    cv::Mat ycrcb;
    cv::cvtColor(bgr, ycrcb, cv::COLOR_BGR2YCrCb);
    std::vector<cv::Mat> ch(3);
    cv::split(ycrcb, ch);

    int sh = std::max(1, h / 2), sw = std::max(1, w / 2);
    cv::Mat ys, crs, cbs;
    cv::resize(ch[0], ys, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
    cv::resize(ch[1], crs, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
    cv::resize(ch[2], cbs, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);

    cv::Mat yf, gx, gy, edge;
    ys.convertTo(yf, CV_32F);
    cv::Sobel(yf, gx, CV_32F, 1, 0, 3);
    cv::Sobel(yf, gy, CV_32F, 0, 1, 3);
    cv::magnitude(gx, gy, edge);
    edge = cv::min(cv::max((edge - 25.0f) / 50.0f, 0.0f), 1.0f);
    cv::dilate(edge, edge, cv::getStructuringElement(cv::MORPH_ELLIPSE, cv::Size(3, 3)));
    cv::GaussianBlur(edge, edge, cv::Size(5, 5), 1.0);

    auto cleanChroma = [&](const cv::Mat& c) {
        cv::Mat bil, med, bf, mf;
        cv::bilateralFilter(c, bil, 5, 22, 22);
        cv::medianBlur(c, med, 5);
        bil.convertTo(bf, CV_32F);
        med.convertTo(mf, CV_32F);
        cv::Mat blended = bf.mul(1.0f - edge) + mf.mul(edge);
        cv::Mat outU8;
        blended.convertTo(outU8, CV_8U);
        cv::resize(outU8, outU8, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
        return outU8;
    };

    ch[1] = cleanChroma(crs);
    ch[2] = cleanChroma(cbs);
    cv::Mat merged, out;
    cv::merge(ch, merged);
    cv::cvtColor(merged, out, cv::COLOR_YCrCb2BGR);
    return out;
}

std::vector<cv::Mat> buildLaplacianPyr(const cv::Mat& img, int levels) {
    std::vector<cv::Mat> gp(levels), lp(levels);
    gp[0] = img;
    for (int i = 1; i < levels; ++i) cv::pyrDown(gp[i - 1], gp[i]);
    for (int i = 0; i < levels - 1; ++i) {
        cv::Mat up;
        cv::pyrUp(gp[i + 1], up, gp[i].size());
        lp[i] = gp[i] - up;
    }
    lp[levels - 1] = gp[levels - 1];
    return lp;
}

cv::Mat reconstructLaplacianPyr(const std::vector<cv::Mat>& lp) {
    cv::Mat cur = lp.back();
    for (int i = static_cast<int>(lp.size()) - 2; i >= 0; --i) {
        cv::Mat up;
        cv::pyrUp(cur, up, lp[i].size());
        cur = up + lp[i];
    }
    return cur;
}

cv::Mat laplacianStereoFuse(const cv::Mat& L, const cv::Mat& R, const cv::Mat& dispFull, const cv::Mat& validMask) {
    const int h = L.rows, w = L.cols;
    cv::Mat mapX(h, w, CV_32F), mapY(h, w, CV_32F);
    for (int y = 0; y < h; ++y) {
        const float* dp = dispFull.ptr<float>(y);
        float* mx = mapX.ptr<float>(y);
        float* my = mapY.ptr<float>(y);
        for (int x = 0; x < w; ++x) {
            mx[x] = static_cast<float>(x) - dp[x];
            my[x] = static_cast<float>(y);
        }
    }
    cv::Mat Rwarp0;
    cv::remap(R, Rwarp0, mapX, mapY, cv::INTER_LINEAR, cv::BORDER_REPLICATE);

    // Fast half-res DIS optical flow residual refinement
    int hs = std::max(1, h / 2), ws = std::max(1, w / 2);
    cv::Mat gL, gRw, gLs, gRws, flowS, flow;
    cv::cvtColor(L, gL, cv::COLOR_BGR2GRAY);
    cv::cvtColor(Rwarp0, gRw, cv::COLOR_BGR2GRAY);
    cv::resize(gL, gLs, cv::Size(ws, hs), 0, 0, cv::INTER_AREA);
    cv::resize(gRw, gRws, cv::Size(ws, hs), 0, 0, cv::INTER_AREA);

    auto dis = cv::DISOpticalFlow::create(cv::DISOpticalFlow::PRESET_FAST);
    dis->setFinestScale(1);
    dis->calc(gLs, gRws, flowS);
    cv::resize(flowS, flow, cv::Size(w, h), 0, 0, cv::INTER_LINEAR);
    flow *= 2.0f;

    cv::Mat flowOk(h, w, CV_32F), inBounds(h, w, CV_32F);
    for (int y = 0; y < h; ++y) {
        const cv::Vec2f* fp = flow.ptr<cv::Vec2f>(y);
        float* mx = mapX.ptr<float>(y);
        float* my = mapY.ptr<float>(y);
        float* okp = flowOk.ptr<float>(y);
        float* ibp = inBounds.ptr<float>(y);
        for (int x = 0; x < w; ++x) {
            float fx = fp[x][0], fy = fp[x][1];
            float mag = std::hypot(fx, fy);
            okp[x] = (mag < 6.0f) ? 1.0f : 0.0f;
            float nx = mx[x] + std::clamp(fx, -6.0f, 6.0f);
            float ny = my[x] + std::clamp(fy, -6.0f, 6.0f);
            mx[x] = nx;
            my[x] = ny;
            ibp[x] = (nx >= 2.0f && nx < w - 2.0f && ny >= 2.0f && ny < h - 2.0f) ? 1.0f : 0.0f;
        }
    }

    cv::Mat Rwarped;
    cv::remap(R, Rwarped, mapX, mapY, cv::INTER_CUBIC, cv::BORDER_REPLICATE);

    cv::Mat Lf, Rf;
    L.convertTo(Lf, CV_32FC3, 1.0 / 255.0);
    Rwarped.convertTo(Rf, CV_32FC3, 1.0 / 255.0);

    cv::Mat absDiff;
    cv::absdiff(Lf, Rf, absDiff);
    std::vector<cv::Mat> dch(3);
    cv::split(absDiff, dch);
    cv::Mat diff = (dch[0] + dch[1] + dch[2]) * (1.0f / 3.0f);
    cv::GaussianBlur(diff, diff, cv::Size(5, 5), 1.0);
    cv::Mat dn = diff / 0.042f;
    cv::Mat photoW;
    cv::exp(-(dn.mul(dn)), photoW);

    cv::Mat vClamped;
    cv::min(cv::max(validMask, 0.15f), 1.0f, vClamped);
    cv::Mat wR = 0.5f * photoW.mul(flowOk).mul(inBounds).mul(vClamped);
    cv::GaussianBlur(wR, wR, cv::Size(5, 5), 1.0);

    const int levels = 4;
    auto lpL = buildLaplacianPyr(Lf, levels);
    auto lpR = buildLaplacianPyr(Rf, levels);
    std::vector<cv::Mat> wp(levels);
    wp[0] = wR;
    for (int i = 1; i < levels; ++i) cv::pyrDown(wp[i - 1], wp[i]);

    std::vector<cv::Mat> lpF(levels);
    for (int lvl = 0; lvl < levels; ++lvl) {
        cv::Mat w3;
        cv::Mat wScalar = wp[lvl];
        if (lvl == 0) {
            std::vector<cv::Mat> l0(3), r0(3);
            cv::split(cv::abs(lpL[0]), l0);
            cv::split(cv::abs(lpR[0]), r0);
            cv::Mat eL = (l0[0] + l0[1] + l0[2]) * (1.0f / 3.0f);
            cv::Mat eR = (r0[0] + r0[1] + r0[2]) * (1.0f / 3.0f);
            cv::GaussianBlur(eL, eL, cv::Size(5, 5), 1.0);
            cv::GaussianBlur(eR, eR, cv::Size(5, 5), 1.0);
            cv::Mat sharpPref = eR / (eL + eR + 1e-4f);
            cv::Mat detailGate = cv::min(cv::max((cv::max(eL, eR) - 0.015f) / 0.04f, 0.0f), 1.0f);
            wScalar = (wp[0] * 2.0f).mul(0.5f * (1.0f - detailGate) + sharpPref.mul(detailGate));
            cv::min(cv::max(wScalar, 0.0f), 0.75f, wScalar);
        }
        cv::cvtColor(wScalar, w3, cv::COLOR_GRAY2BGR);
        lpF[lvl] = lpL[lvl].mul(cv::Scalar::all(1.0) - w3) + lpR[lvl].mul(w3);
    }

    cv::Mat rec = reconstructLaplacianPyr(lpF);
    cv::Mat fusedU8;
    rec.convertTo(fusedU8, CV_8UC3, 255.0);
    return suppressLateralCa(fusedU8);
}

// v6 Flagship Log-Luminance Tone + Chroma-Preserving Scaling + Skin-Protected Vibrance
// (Replaces flat/muddy Mertens HDR with clean black-anchored shadows, filmic contrast, and natural skin tones!)
cv::Mat applyToneAndProfile(const cv::Mat& bgr, int profileId, float hdrStrength, float microContrast, float vibrance) {
    struct Prof { float warmth; float stB, stG, stR; bool isNight; };
    static const Prof PROFS[5] = {
        { 0.000f,  0.000f, 0.000f,  0.000f, false }, // 0 Natural Flagship
        { 0.038f,  0.012f, 0.004f, -0.005f, false }, // 1 Warm Film
        {-0.008f,  0.000f, 0.000f,  0.000f, false }, // 2 Crisp Daylight
        { 0.012f,  0.006f, 0.002f,  0.000f, true  }, // 3 Clean Night
        { 0.000f,  0.000f, 0.000f,  0.000f, false }, // 4 Original Neutral
    };
    const Prof& prof = PROFS[std::clamp(profileId, 0, 4)];

    // Fast bypass when completely neutral
    if (profileId == 4 && hdrStrength < 0.01f && microContrast < 0.01f && vibrance < 0.01f) {
        return bgr.clone();
    }

    cv::Mat src = bgr;
    if (prof.isNight) {
        cv::Mat ycrcb;
        cv::cvtColor(bgr, ycrcb, cv::COLOR_BGR2YCrCb);
        std::vector<cv::Mat> ch(3);
        cv::split(ycrcb, ch);
        int sh = std::max(1, bgr.rows / 2), sw = std::max(1, bgr.cols / 2);
        for (int c = 1; c <= 2; ++c) {
            cv::Mat s, b;
            cv::resize(ch[c], s, cv::Size(sw, sh), 0, 0, cv::INTER_AREA);
            cv::bilateralFilter(s, b, 7, 28, 28);
            cv::resize(b, ch[c], bgr.size(), 0, 0, cv::INTER_LINEAR);
        }
        cv::merge(ch, ycrcb);
        cv::cvtColor(ycrcb, src, cv::COLOR_YCrCb2BGR);
    }

    // Precompute 256-entry sRGB -> Linear LUT for fast ARM NEON execution
    static float srgbToLin[256];
    static bool lutInit = false;
    if (!lutInit) {
        for (int i = 0; i < 256; ++i) srgbToLin[i] = std::pow(i / 255.0f, 2.2f);
        lutInit = true;
    }

    const int h = src.rows, w = src.cols;
    cv::Mat guideF(h, w, CV_32FC3), linMat(h, w, CV_32FC3), lumaMat(h, w, CV_32F), logL(h, w, CV_32F);
    for (int y = 0; y < h; ++y) {
        const cv::Vec3b* sp = src.ptr<cv::Vec3b>(y);
        cv::Vec3f* gp = guideF.ptr<cv::Vec3f>(y);
        cv::Vec3f* lp = linMat.ptr<cv::Vec3f>(y);
        float* yp = lumaMat.ptr<float>(y);
        float* lgp = logL.ptr<float>(y);
        for (int x = 0; x < w; ++x) {
            uint8_t b8 = sp[x][0], g8 = sp[x][1], r8 = sp[x][2];
            gp[x] = cv::Vec3f(b8 * (1.0f / 255.0f), g8 * (1.0f / 255.0f), r8 * (1.0f / 255.0f));
            float bl = srgbToLin[b8], gl = srgbToLin[g8], rl = srgbToLin[r8];
            lp[x] = cv::Vec3f(bl, gl, rl);
            float lum = 0.114f * bl + 0.587f * gl + 0.299f * rl;
            yp[x] = lum;
            lgp[x] = std::log(lum + 1e-3f);
        }
    }

    // Smooth edge-preserving log-luminance base (zero halo, 2x faster than Mertens pyramid!)
    int sub = (std::max(h, w) > 2000) ? 8 : 4;
    cv::Mat baseLog = fastGuidedFilterRgb(guideF, logL, 48, 0.04f, sub);

    const float shBoost = (prof.isNight ? 0.45f : 0.28f) * hdrStrength;
    const float hiComp  = 0.22f * hdrStrength;
    const float detailGain = 1.0f + 0.35f * microContrast;
    const float sCurveGain = (0.045f + 0.18f * microContrast) * 3.2f;
    const float gainB = 1.0f - prof.warmth * 0.8f;
    const float gainR = 1.0f + prof.warmth;

    cv::Mat outU8(h, w, CV_8UC3);
    for (int y = 0; y < h; ++y) {
        const cv::Vec3f* linP = linMat.ptr<cv::Vec3f>(y);
        const float* lumP = lumaMat.ptr<float>(y);
        const float* logP = logL.ptr<float>(y);
        const float* baseLP = baseLog.ptr<float>(y);
        cv::Vec3b* dp = outU8.ptr<cv::Vec3b>(y);

        for (int x = 0; x < w; ++x) {
            float luma = lumP[x];
            float bl = std::exp(baseLP[x]);
            float detailLog = logP[x] - baseLP[x];

            // 1) Black-anchored shadow lift + gentle highlight shoulder compression
            float shMask = std::pow(std::clamp(1.0f - bl * 2.5f, 0.0f, 1.0f), 1.6f)
                         * std::clamp(bl / 0.015f, 0.0f, 1.0f);
            float hiMask = std::pow(std::clamp((bl - 0.45f) / 0.55f, 0.0f, 1.0f), 1.8f);
            float baseAdj = bl * (1.0f + shBoost * shMask) * (1.0f - hiComp * hiMask);

            float lumaNew = std::clamp(baseAdj * std::exp(detailLog * detailGain), 1e-5f, 1.5f);

            // 2) Crisp perceptual S-curve (preserves rich darks & clean brights!)
            float lp = std::pow(std::clamp(lumaNew, 0.0f, 1.0f), 1.0f / 2.2f);
            float sCurve = lp + sCurveGain * lp * (1.0f - lp) * (lp - 0.42f);
            float lumaFinal = std::pow(std::clamp(sCurve, 1e-5f, 1.0f), 2.2f);

            // 3) Chroma-preserving luminance transfer (keeps skin & sky hues natural!)
            float ratio = std::clamp(lumaFinal / (luma + 1e-4f), 0.5f, 2.2f);
            float chromaScale = std::pow(ratio, 0.72f);

            float bLin = lumaFinal + (linP[x][0] - luma) * chromaScale;
            float gLin = lumaFinal + (linP[x][1] - luma) * chromaScale;
            float rLin = lumaFinal + (linP[x][2] - luma) * chromaScale;

            float b = std::pow(std::clamp(bLin, 0.0f, 1.0f), 1.0f / 2.2f);
            float g = std::pow(std::clamp(gLin, 0.0f, 1.0f), 1.0f / 2.2f);
            float r = std::pow(std::clamp(rLin, 0.0f, 1.0f), 1.0f / 2.2f);

            // Warmth & subtle film shadow tint
            b = std::clamp(b * gainB, 0.0f, 1.0f);
            r = std::clamp(r * gainR, 0.0f, 1.0f);
            if (prof.stB != 0.0f || prof.stG != 0.0f || prof.stR != 0.0f) {
                float lumS = 0.114f * b + 0.587f * g + 0.299f * r;
                float sm = std::clamp(1.0f - lumS * 2.2f, 0.0f, 1.0f);
                b = std::clamp(b + prof.stB * sm, 0.0f, 1.0f);
                g = std::clamp(g + prof.stG * sm, 0.0f, 1.0f);
                r = std::clamp(r + prof.stR * sm, 0.0f, 1.0f);
            }

            // 4) Skin-tone-protected vibrance (protects warm skin hues ~10-48 deg!)
            if (vibrance > 0.005f) {
                float mx = std::max({r, g, b});
                float mn = std::min({r, g, b});
                float delta = mx - mn;
                if (delta > 1e-4f && mx > 1e-4f) {
                    float hueDeg = 0.0f;
                    if (mx == r) hueDeg = 60.0f * std::fmod((g - b) / delta + 6.0f, 6.0f);
                    else if (mx == g) hueDeg = 60.0f * ((b - r) / delta + 2.0f);
                    else hueDeg = 60.0f * ((r - g) / delta + 4.0f);

                    float skinDist = std::min(std::abs(hueDeg - 26.0f), 360.0f - std::abs(hueDeg - 26.0f));
                    float skinProtect = std::clamp((skinDist - 12.0f) / 20.0f, 0.25f, 1.0f);
                    float sat = delta / mx;
                    float boost = 1.0f + vibrance * skinProtect * (1.0f - sat);
                    float lumS = 0.114f * b + 0.587f * g + 0.299f * r;
                    b = std::clamp(lumS + (b - lumS) * boost, 0.0f, 1.0f);
                    g = std::clamp(lumS + (g - lumS) * boost, 0.0f, 1.0f);
                    r = std::clamp(lumS + (r - lumS) * boost, 0.0f, 1.0f);
                }
            }

            dp[x][0] = static_cast<uint8_t>(std::round(b * 255.0f));
            dp[x][1] = static_cast<uint8_t>(std::round(g * 255.0f));
            dp[x][2] = static_cast<uint8_t>(std::round(r * 255.0f));
        }
    }
    return outU8;
}

void packDisparityRg8(const cv::Mat& disp, uint8_t* dstRg8, float& outMin, float& outRange, float& outP02, float& outP98) {
    outP02 = computePercentile(disp, 0.02f);
    outP98 = computePercentile(disp, 0.98f);
    double dMinD = 0, dMaxD = 0;
    cv::minMaxLoc(disp, &dMinD, &dMaxD);
    outMin = static_cast<float>(dMinD);
    outRange = std::max(1e-3f, static_cast<float>(dMaxD - dMinD));
    const float invRange = 1.0f / outRange;

    const int h = disp.rows, w = disp.cols;
    for (int y = 0; y < h; ++y) {
        const float* sp = disp.ptr<float>(y);
        uint8_t* dp = dstRg8 + (y * w * 2);
        for (int x = 0; x < w; ++x) {
            float norm = std::clamp((sp[x] - outMin) * invRange, 0.0f, 1.0f);
            uint32_t q16 = static_cast<uint32_t>(std::round(norm * 65535.0f));
            dp[x * 2]     = static_cast<uint8_t>((q16 >> 8) & 0xFF);
            dp[x * 2 + 1] = static_cast<uint8_t>(q16 & 0xFF);
        }
    }
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeCreateSession(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new StereoSession());
}

JNIEXPORT void JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeReleaseSession(JNIEnv*, jobject, jlong ptr) {
    delete reinterpret_cast<StereoSession*>(ptr);
}

JNIEXPORT jintArray JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeLoadAndProcessPreview(
    JNIEnv* env, jobject, jlong ptr, jbyteArray jpegBytes, jint targetPreviewWidth) {
    auto* s = reinterpret_cast<StereoSession*>(ptr);
    jintArray res = env->NewIntArray(4);
    jint zeros[4] = {0, 0, 0, 0};
    if (!s || !jpegBytes) {
        env->SetIntArrayRegion(res, 0, 4, zeros);
        return res;
    }

    jsize len = env->GetArrayLength(jpegBytes);
    std::vector<uint8_t> buf(len);
    env->GetByteArrayRegion(jpegBytes, 0, len, reinterpret_cast<jbyte*>(buf.data()));

    cv::Mat sbs = cv::imdecode(buf, cv::IMREAD_COLOR);
    if (sbs.empty() || sbs.cols < 64) {
        LOGE("imdecode failed");
        env->SetIntArrayRegion(res, 0, 4, zeros);
        return res;
    }

    int halfW = sbs.cols / 2;
    cv::Mat Lfull = sbs(cv::Rect(0, 0, halfW, sbs.rows));
    cv::Mat Rfull = sbs(cv::Rect(halfW, 0, halfW, sbs.rows));
    s->fullW = halfW;
    s->fullH = sbs.rows;

    float scale = std::min(1.0f, static_cast<float>(targetPreviewWidth) / static_cast<float>(halfW));
    int pw = std::max(64, static_cast<int>(std::round(halfW * scale)));
    int ph = std::max(64, static_cast<int>(std::round(sbs.rows * scale)));
    s->previewW = pw;
    s->previewH = ph;
    s->hasAiDepth = false;

    cv::resize(Lfull, s->origL, cv::Size(pw, ph), 0, 0, cv::INTER_AREA);
    cv::Mat Rprev;
    cv::resize(Rfull, Rprev, cv::Size(pw, ph), 0, 0, cv::INTER_AREA);

    s->rectR = fineRectifyAndColorMatch(s->origL, Rprev, s->geom, true);
    computeSgbm(*s, std::min(720, pw));
    s->fusedPreview = laplacianStereoFuse(s->origL, s->rectR, s->dispSgbmFull, s->validFull);
    s->polishedPreview = s->fusedPreview.clone();

    jint dims[4] = {pw, ph, s->fullW, s->fullH};
    env->SetIntArrayRegion(res, 0, 4, dims);
    return res;
}

JNIEXPORT jbyteArray JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeGetLeftRgb(
    JNIEnv* env, jobject, jlong ptr, jint outW, jint outH) {
    auto* s = reinterpret_cast<StereoSession*>(ptr);
    cv::Mat resized, rgb;
    cv::resize(s->origL, resized, cv::Size(outW, outH), 0, 0, cv::INTER_AREA);
    cv::cvtColor(resized, rgb, cv::COLOR_BGR2RGB);
    if (!rgb.isContinuous()) rgb = rgb.clone();

    jbyteArray out = env->NewByteArray(outW * outH * 3);
    env->SetByteArrayRegion(out, 0, outW * outH * 3, reinterpret_cast<const jbyte*>(rgb.data));
    return out;
}

JNIEXPORT jfloatArray JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeFuseAiDepth(
    JNIEnv* env, jobject, jlong ptr, jfloatArray aiDepthArr, jint aiW, jint aiH) {
    auto* s = reinterpret_cast<StereoSession*>(ptr);
    cv::Mat aiMat(aiH, aiW, CV_32F);
    env->GetFloatArrayRegion(aiDepthArr, 0, aiW * aiH, aiMat.ptr<float>());

    s->dispAiFused = fuseSgbmWithAi(s->origL, s->dispSgbmRaw, s->validSgbmRaw, aiMat, s->sgbmScale);
    s->hasAiDepth = true;

    float p02 = computePercentile(s->dispAiFused, 0.02f);
    float p98 = computePercentile(s->dispAiFused, 0.98f);
    jfloatArray out = env->NewFloatArray(2);
    jfloat vals[2] = {p02, p98};
    env->SetFloatArrayRegion(out, 0, 2, vals);
    return out;
}

JNIEXPORT jboolean JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeApplyToneAndProfile(
    JNIEnv*, jobject, jlong ptr, jint profileId, jfloat hdrStrength, jfloat microContrast, jfloat vibrance) {
    auto* s = reinterpret_cast<StereoSession*>(ptr);
    if (!s || s->fusedPreview.empty()) return JNI_FALSE;
    s->polishedPreview = applyToneAndProfile(s->fusedPreview, profileId, hdrStrength, microContrast, vibrance);
    return JNI_TRUE;
}

JNIEXPORT jfloatArray JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeCopyPreviewBuffers(
    JNIEnv* env, jobject, jlong ptr, jboolean useAiDepth,
    jobject outOrigRgba, jobject outPolishedRgba, jobject outDispRg8) {
    auto* s = reinterpret_cast<StereoSession*>(ptr);
    auto* origDst = static_cast<uint8_t*>(env->GetDirectBufferAddress(outOrigRgba));
    auto* polDst  = static_cast<uint8_t*>(env->GetDirectBufferAddress(outPolishedRgba));
    auto* dispDst = static_cast<uint8_t*>(env->GetDirectBufferAddress(outDispRg8));

    cv::Mat origRgba(s->previewH, s->previewW, CV_8UC4, origDst);
    cv::Mat polRgba(s->previewH, s->previewW, CV_8UC4, polDst);
    cv::cvtColor(s->origL, origRgba, cv::COLOR_BGR2RGBA);
    cv::cvtColor(s->polishedPreview, polRgba, cv::COLOR_BGR2RGBA);

    const cv::Mat& disp = (useAiDepth && s->hasAiDepth) ? s->dispAiFused : s->dispSgbmFull;
    float dMin = 0, dRange = 1, p02 = 0, p98 = 10;
    packDisparityRg8(disp, dispDst, dMin, dRange, p02, p98);

    jfloatArray meta = env->NewFloatArray(4);
    jfloat vals[4] = {dMin, dRange, p02, p98};
    env->SetFloatArrayRegion(meta, 0, 4, vals);
    return meta;
}

JNIEXPORT jfloat JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeSampleFocusDisparity(
    JNIEnv*, jobject, jlong ptr, jboolean useAiDepth, jfloat normX, jfloat normY) {
    auto* s = reinterpret_cast<StereoSession*>(ptr);
    if (!s || s->dispSgbmFull.empty()) return 0.0f;
    const cv::Mat& disp = (useAiDepth && s->hasAiDepth) ? s->dispAiFused : s->dispSgbmFull;
    int cx = std::clamp(static_cast<int>(normX * disp.cols), 0, disp.cols - 1);
    int cy = std::clamp(static_cast<int>(normY * disp.rows), 0, disp.rows - 1);
    int r = 18;
    cv::Rect roi(std::max(0, cx - r), std::max(0, cy - r),
                 std::min(disp.cols - std::max(0, cx - r), 2 * r),
                 std::min(disp.rows - std::max(0, cy - r), 2 * r));
    return computePercentile(disp(roi).clone(), 0.5f);
}

JNIEXPORT jfloatArray JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativePrepareFullResExport(
    JNIEnv* env, jobject, jlong ptr, jbyteArray jpegBytes, jboolean useAiDepth,
    jint profileId, jfloat hdrStrength, jfloat microContrast, jfloat vibrance,
    jobject outPolishedRgba, jobject outDispRg8) {
    auto* s = reinterpret_cast<StereoSession*>(ptr);
    jsize len = env->GetArrayLength(jpegBytes);
    std::vector<uint8_t> buf(len);
    env->GetByteArrayRegion(jpegBytes, 0, len, reinterpret_cast<jbyte*>(buf.data()));

    cv::Mat sbs = cv::imdecode(buf, cv::IMREAD_COLOR);
    int halfW = sbs.cols / 2;
    int fullH = sbs.rows;
    cv::Mat L = sbs(cv::Rect(0, 0, halfW, fullH)).clone();
    cv::Mat R = sbs(cv::Rect(halfW, 0, halfW, fullH)).clone();

    // Reuse cached rectification geometry!
    cv::Mat Rrect = fineRectifyAndColorMatch(L, R, s->geom, false);

    // Upsample SGBM & selected depth map cleanly to full 3840x2880 via guided filter
    float scaleUp = static_cast<float>(halfW) / static_cast<float>(s->previewW);
    cv::Mat dispSgbmUp, validUp;
    cv::resize(s->dispSgbmFull, dispSgbmUp, cv::Size(halfW, fullH), 0, 0, cv::INTER_LINEAR);
    dispSgbmUp *= scaleUp;
    cv::resize(s->validFull, validUp, cv::Size(halfW, fullH), 0, 0, cv::INTER_LINEAR);

    cv::Mat fused = laplacianStereoFuse(L, Rrect, dispSgbmUp, validUp);
    cv::Mat polished = applyToneAndProfile(fused, profileId, hdrStrength, microContrast, vibrance);

    const cv::Mat& srcDisp = (useAiDepth && s->hasAiDepth) ? s->dispAiFused : s->dispSgbmFull;
    cv::Mat dispFull;
    cv::resize(srcDisp, dispFull, cv::Size(halfW, fullH), 0, 0, cv::INTER_LINEAR);
    dispFull *= scaleUp;
    cv::Mat guide;
    L.convertTo(guide, CV_32FC3, 1.0 / 255.0);
    dispFull = fastGuidedFilterRgb(guide, dispFull, 8, 2e-5f, 4);

    auto* polDst  = static_cast<uint8_t*>(env->GetDirectBufferAddress(outPolishedRgba));
    auto* dispDst = static_cast<uint8_t*>(env->GetDirectBufferAddress(outDispRg8));
    cv::Mat polRgba(fullH, halfW, CV_8UC4, polDst);
    cv::cvtColor(polished, polRgba, cv::COLOR_BGR2RGBA);

    float dMin = 0, dRange = 1, p02 = 0, p98 = 10;
    packDisparityRg8(dispFull, dispDst, dMin, dRange, p02, p98);

    jfloatArray meta = env->NewFloatArray(6);
    jfloat vals[6] = {static_cast<float>(halfW), static_cast<float>(fullH), dMin, dRange, p02, p98};
    env->SetFloatArrayRegion(meta, 0, 6, vals);
    return meta;
}

JNIEXPORT jbyteArray JNICALL
Java_com_beampro_studio_engine_NativeStereoEngine_nativeExportEnhancedSbsJpeg(
    JNIEnv* env, jobject, jlong ptr, jbyteArray jpegBytes,
    jint profileId, jfloat hdrStrength, jfloat microContrast, jfloat vibrance, jint quality) {
    auto* s = reinterpret_cast<StereoSession*>(ptr);
    jsize len = env->GetArrayLength(jpegBytes);
    std::vector<uint8_t> buf(len);
    env->GetByteArrayRegion(jpegBytes, 0, len, reinterpret_cast<jbyte*>(buf.data()));

    cv::Mat sbs = cv::imdecode(buf, cv::IMREAD_COLOR);
    int halfW = sbs.cols / 2;
    int fullH = sbs.rows;
    cv::Mat L = sbs(cv::Rect(0, 0, halfW, fullH)).clone();
    cv::Mat R = sbs(cv::Rect(halfW, 0, halfW, fullH)).clone();
    cv::Mat Rrect = fineRectifyAndColorMatch(L, R, s->geom, false);

    cv::Mat Lp = applyToneAndProfile(suppressLateralCa(L), profileId, hdrStrength, microContrast, vibrance);
    cv::Mat Rp = applyToneAndProfile(suppressLateralCa(Rrect), profileId, hdrStrength, microContrast, vibrance);

    cv::Mat outSbs;
    cv::hconcat(Lp, Rp, outSbs);

    std::vector<uint8_t> encoded;
    cv::imencode(".jpg", outSbs, encoded, {cv::IMWRITE_JPEG_QUALITY, quality});

    jbyteArray out = env->NewByteArray(static_cast<jsize>(encoded.size()));
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(encoded.size()), reinterpret_cast<const jbyte*>(encoded.data()));
    return out;
}

} // extern "C"
