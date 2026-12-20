// Temporal decoding adapted from SponsorSkipperNet v1.6, MIT (see LICENSE.ssn).
#pragma once
#include "features.h"
#include <cstdint>

namespace ssn {
struct Scores {
    float video=0;
    Floats p, start, end, left, right;
    using Span = pair<int,int>;
    static int peak(const Floats& values,int lo,int hi) {
        return max_element(values.begin()+lo,values.begin()+hi)-values.begin();
    }

    static double boundary(const Floats& b,int lo,int hi,double offset,double fallback) {
        if (hi<=lo) return fallback;
        int k=peak(b,lo,hi);
        if(b[k]<.25) return fallback;
        double w=0, t=0;
        for(int i=max(0,k-2);i<=min(int(b.size())-1,k+2);i++) {
            double v=max(0.,b[i]-.12);
            w+=v; t+=v*(i+.5)*.25;
        }
        t/=w;
        bool strong=b[k]>=.45;
        double weight=strong?.30:.45;
        return abs(t-offset)>(strong?6:10)?t:t+weight*(offset-t);
    }

    double median(int s,int e,const Floats& offsets,int sign,double high) const {
        vector<pair<double,float>> votes;
        double total=0;
        for(int pass=0;pass<2 && votes.empty();pass++) for(int i=s;i<=e;i++) {
            if(!pass && p[i]<high*.85) continue;
            double t=(i+.5)*.25+sign*offsets[i];
            votes.emplace_back(t,p[i]);
            total+=p[i];
        }
        sort(votes.begin(),votes.end());
        double w=0;
        for(auto [t,v]:votes) if((w+=v)>=total*.5) return t;
        return votes.back().first;
    }

    void decode(int category,vector<int64_t>& result) const {
        int n=p.size(),minimum=category?20:24;
        if(video<.25 || n<minimum) return;
        float high=category?.65f:.85f;
        Floats smooth(n);
        for(int i=0;i<n;i++)
            smooth[i]=p[i]*.6f+((i?p[i-1]:0)+(i+1<n?p[i+1]:0))*.2f;
        vector<Span> raw;
        auto expand=[&](int s,int e,double leftGate,double rightGate) {
            while(s>0 && smooth[s-1]>=leftGate) --s;
            while(e+1<n && smooth[e+1]>=rightGate) ++e;
            raw.emplace_back(s,e);
        };
        for(int i=0;i<n;i++) if(smooth[i]>=high) {
            expand(i,i,.8*high,.68*high);
            i=raw.back().second;
        }
        if(!category && video>=.96) {
            // Rescue sustained reads just below the peak threshold.
            double sum=0,ref=.82*high;
            int bad=0;
            vector<Span> plateaus;
            for(int i=0;i<n;i++) {
                sum+=smooth[i]; bad+=smooth[i]<ref;
                if(i>=80) {sum-=smooth[i-80];bad-=smooth[i-80]<ref;}
                if(i>=79 && !bad && sum>=80*.96*high) {
                    if(!plateaus.empty() && plateaus.back().second>=i-80) plateaus.back().second=i;
                    else plateaus.emplace_back(i-79,i);
                }
            }
            for(auto [s,e]:plateaus) {
                bool rescue=smooth[peak(smooth,s,e+1)]<high;
                expand(s,e,rescue?.8*ref:.8*high,rescue?.68*ref:.68*high);
            }
        }
        sort(raw.begin(),raw.end());
        vector<Span> ranges,spans;
        for(auto [s,e]:raw) {
            if(!ranges.empty() && s<=ranges.back().second+1) ranges.back().second=max(e,ranges.back().second);
            else ranges.emplace_back(s,e);
        }
        for(auto [s,e]:ranges) {
            if(!spans.empty() && s-spans.back().second<=11) {
                int prev=spans.back().second;
                if(end[peak(end,max(0,prev-1),min(n,s+1))]<.5 ||
                    start[peak(start,prev,min(n,s+2))]<.5) {
                    s=spans.back().first;
                    spans.pop_back();
                }
            }
            for(int k=s+minimum;k<=e-minimum;k++) {
                if(end[k]<.45 || end[k]+1e-6<end[peak(end,k-2,k+3)]) continue;
                int j=peak(start,k+1,min(e-minimum+1,k+13));
                if(start[j]>=.45 && (*min_element(smooth.begin()+k,smooth.begin()+j+1)<.95*high ||
                    (end[k]>=.65 && start[j]>=.65))) {
                    spans.emplace_back(s,k);
                    s=j; k=s+minimum-1;
                }
            }
            spans.emplace_back(s,e);
        }
        double previous=0;
        for(size_t i=0;i<spans.size();i++) {
            auto [s,e]=spans[i];
            double a=s*.25,b=(e+1)*.25,md=minimum*.25;
            double x=median(s,e,left,-1,high),y=median(s,e,right,1,high);
            int lo=i?spans[i-1].second+1:0,hi=i+1<spans.size()?spans[i+1].first:n;
            double from=boundary(start,max(lo,s-16),min(e-7,s+41),x,
                .65*min(max(x,a-5),b-md)+.35*a);
            double to=boundary(end,max(s+8,e-32),min(hi,e+21),y,
                .65*min(max(y,from+md),b+5)+.35*b);
            from=max(from,previous); to=min(to,n*.25);
            if(to-from<md || (!category && to-from<15 && video<.97)) continue;
            result.insert(result.end(),{category,llround(from*100)*10,llround(to*100)*10});
            previous=to;
        }
    }
};
} // namespace ssn
