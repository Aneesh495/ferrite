#!/usr/bin/env python3
"""Actual Groovy source CLI versus independent exact input arithmetic."""
import decimal
import math
import random
import struct
import subprocess
import tempfile
from fractions import Fraction
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RUN = ROOT / "study/finite-stats/run.sh"
MODES = ["COUNT","SUM","MIN","MAX","AVG","STDDEV","LAST"]

def bits(value):
    return struct.pack(">d", value).hex()

def rounded(q):
    try:
        return float(q)
    except OverflowError:
        return -math.inf if q < 0 else math.inf

def reference(mode, xs):
    if not xs:
        return 0.0
    if mode=="COUNT": return float(len(xs))
    if mode=="MIN": return min(xs)
    if mode=="MAX": return max(xs)
    if mode=="LAST": return xs[-1]
    q=[Fraction.from_float(x) for x in xs]
    n=len(q)
    total=sum(q)
    if mode=="SUM": return rounded(total)
    if mode=="AVG": return rounded(total/n)
    if n<2: return 0.0
    variance=(n*sum(x*x for x in q)-total*total)/(n*(n-1))
    with decimal.localcontext() as ctx:
        ctx.prec=1200
        return float((decimal.Decimal(variance.numerator)/decimal.Decimal(variance.denominator)).sqrt())

def verify():
    m=float.fromhex("0x1.fffffffffffffp+1023")
    u=float.fromhex("0x0.0000000000001p-1022")
    samples=[
        [], [1.0], [-0.0], [m,m,-m], [m,m], [m,-m],
        [m,m,-m,-m,3.0], [u,u,-u], [u,u,u], [u,-u],
        [0.0,-0.0], [-0.0,0.0], [1e308,1.0,-1e308],
        [2.0**53,1.0,1.0], [1e200,-1e200], [1e-200,-1e-200],
        [2.0,4.0,8.0], [1.0,1.0,1.0],
    ]
    rng=random.Random(650)
    for i in range(24):
        samples.append([math.ldexp(rng.choice([-1,1])*rng.randint(1,1023)/1024,
                                   rng.randint(-1030,1000)) for _ in range(2+i%7)])
    assert len({tuple(map(bits,x)) for x in samples}) == len(samples)
    cases=[(mode,xs) for xs in samples for mode in MODES]
    commands="".join(mode+" "+" ".join(x.hex() for x in xs)+"\n" for mode,xs in cases)
    with tempfile.TemporaryDirectory() as cwd:
        p=subprocess.run(["bash",str(RUN),"--batch"],cwd=cwd,input=commands,text=True,
                         capture_output=True)
        assert p.returncode == 0, (p.returncode,p.stdout[-4000:],p.stderr[-8000:])
        actual=p.stdout.splitlines()
        expected=[bits(reference(mode,xs)) for mode,xs in cases]
        assert len(actual)==len(expected),(len(actual),len(expected),p.stderr)
        for case,a,b in zip(cases,actual,expected):
            assert a==b,(case[0],[x.hex() for x in case[1]],a,b)
        one=subprocess.run(["bash",str(RUN),"SUM","0x1.0p+53","1","1"],cwd=cwd,
                           text=True,capture_output=True)
        assert one.returncode == 0, (one.returncode,one.stderr)
        assert one.stdout.strip()==bits(2.0**53+2.0)
        for argv in (["SUM","NaN"],["AVG","Infinity"],["SUM","not-a-number"],["UNKNOWN","1"],
                     ["SUM"]+["0"]*257):
            bad=subprocess.run(["bash",str(RUN),*argv],cwd=cwd,text=True,capture_output=True)
            assert bad.returncode==2 and "finite-stats:" in bad.stderr,(argv[:2],bad.returncode,bad.stderr)
    print(f"finite stats source CLI: {len(samples)} distinct vectors, {len(cases)} exact binary64 results, 5 invalid controls and one single-vector query")

if __name__ == "__main__":
    verify()
