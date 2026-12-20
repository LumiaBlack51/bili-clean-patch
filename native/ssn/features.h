// SponsorSkipperNet v1.6 feature contract. Derived from inference/predict.py.
// Copyright (c) 2026 SponsorSkipperNet Contributors, MIT (see LICENSE.ssn).
#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <complex>
#include <numeric>
#include <vector>
#include "cmvn.h"

namespace ssn {
using namespace std;
using Floats = vector<float>;
constexpr int rate = 16000, step = 4000;
constexpr double pi = 3.141592653589793;

// 25 ms Hamming, 10 ms hop. Sparse triangular filters avoid a dense 80 x 256 multiply.
struct Frontend {
    array<float,400> window;
    array<int,512> reverse{};
    array<complex<float>,256> roots;
    array<vector<pair<int,float>>,80> filters;
    Frontend() {
        for (int i=0;i<400;i++) window[i]=.54-.46*cos(2*pi*i/399);
        for (int i=1;i<512;i++) reverse[i]=(reverse[i/2]>>1)|((i&1)<<8);
        for (int i=0;i<256;i++) {
            roots[i]=polar(1.f,float(-2*pi*i/512));
            double pos=81*log((700.+i*rate/512.)/720.)/log(8700./720.)-1;
            for(int m=0;m<80;m++) if(abs(pos-m)<1) filters[m].emplace_back(i,1-abs(pos-m));
        }
    }

    void frame(const float* x,float* mel) const {
        array<complex<float>,512> a{};
        double mean=accumulate(x,x+400,0.)/400;
        float prev=x[0]-mean;
        for(int i=0;i<400;i++) {
            float v=x[i]-mean;
            a[reverse[i]]=(v-.97f*prev)*window[i]*32768.f;
            prev=v;
        }
        for(int h=1;h<512;h*=2) for(int j=0;j<512;j+=2*h) for(int k=0;k<h;k++) {
            auto t=roots[k*(256/h)]*a[j+k+h];
            a[j+k+h]=a[j+k]-t;
            a[j+k]+=t;
        }
        for(int m=0;m<80;m++) {
            float power=0;
            for(auto [i,w]:filters[m]) power+=norm(a[i])*w;
            mel[m]=logf(max(power,1.1920929e-7f));
        }
    }

    static Floats lfr(const Floats& mel,int frames) {
        int n=(frames+5)/6;
        Floats out(n*560);
        for(int i=0;i<n;i++) for(int j=0;j<560;j++) {
            int t=clamp(6*i+j/80-3,0,frames-1);
            out[i*560+j]=(mel[t*80+j%80]+cmvnMean[j])*cmvnScale[j];
        }
        return out;
    }

    static void acoustic(const float* x,int n,const Floats& mel,int first,int last,float* out) {
        double energy=0,sum=0,squares=0;
        int silent=0,zc=0;
        for(int k=0;k<10;k++) {
            int s=k*(n/10),e=k==9?n:s+n/10;
            double sub=0;
            for(int i=s;i<e;i++) {
                sub+=x[i]*x[i];
                zc+=i>0 && (x[i]<0)!=(x[i-1]<0);
            }
            double rms=sqrt(sub/(e-s)),v=log10(rms+1e-5);
            energy+=sub; silent+=rms<.008; sum+=v; squares+=v*v;
        }
        out[0]=clamp((log10(sqrt(energy/n)+1e-5)+2.5)/2,-2.,2.);
        out[1]=silent*.1;
        out[2]=min(2.,sqrt(max(0.,squares/10-sum*sum/100)));
        out[3]=min(2.,4.*zc/(n-1));
        double avg[80]{},flux=0;
        for(int t=first;t<last;t++) {
            double d=0;
            for(int m=0;m<80;m++) {
                int j=t*80+m;
                avg[m]+=mel[j]/(last-first);
                if(t>first) { double diff=mel[j]-mel[j-80]; d+=diff*diff; }
            }
            flux+=sqrt(d);
        }
        double all=accumulate(avg,avg+80,0.)/80,var=0;
        for(double v:avg) var+=(v-all)*(v-all);
        out[4]=clamp((accumulate(avg,avg+20,0.)/20-all)/10,-2.,2.);
        out[5]=clamp((accumulate(avg+55,avg+80,0.)/25-all)/10,-2.,2.);
        out[6]=min(2.5,flux/max(1,last-first-1)/30);
        out[7]=min(2.5,sqrt(var/80)/5);
    }
};
} // namespace ssn
