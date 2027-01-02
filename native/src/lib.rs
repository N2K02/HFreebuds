#![cfg_attr(not(test), no_std)]
// No runtime, allocator, or third-party dependencies are needed by this bounded kernel.
#[cfg(not(test))]
unsafe extern "C" { fn abort() -> !; }
#[cfg(not(test))]
#[panic_handler]
fn panic(_: &core::panic::PanicInfo<'_>) -> ! { unsafe { abort() } }

const MAX:usize=4101;
const fn table()->[u16;256] {let mut t=[0u16;256];let mut i=0;while i<256{let mut crc=(i as u16)<<8;let mut j=0;while j<8{crc=if crc&0x8000!=0{(crc<<1)^0x1021}else{crc<<1};j+=1;} t[i]=crc;i+=1;}t}
const TABLE:[u16;256]=table();
fn crc(b:&[u8])->u16{b.iter().fold(0,|v,&x|(v<<8)^TABLE[((v>>8) as u8^x) as usize])}
fn body(b:&[u8],j:usize)->Option<usize>{
 if b.len()-j<4{return None}
 let len=u16::from_be_bytes([b[j+1],b[j+2]]) as usize;
 if !(3..=4096).contains(&len){None}else{Some(len+5)}
}
fn valid(b:&[u8],j:usize)->bool{
 match body(b,j){Some(total) if total<=b.len()-j=>{let end=j+total-2;crc(&b[j..end])==u16::from_be_bytes([b[end],b[end+1]])},_=>false}
}
// Both output formats share one stream traversal; the packet consumer can
// index TLVs immediately without building an intermediate frame table.
fn visit_frames(b:&[u8],mut emit:impl FnMut(usize,usize)->Option<()>)->Option<usize>{
 if b.len()>MAX{return None}
 let mut start=0usize;
 while start<b.len(){
   while start<b.len()&&b[start]!=0x5a{start+=1}
   if b.len()-start<4{break}
   let Some(total)=body(b,start) else {start+=1;continue};
   if b.len()-start<total {
    let mut next=start+1;
    // Recovery already checks the candidate's CRC. Emit it immediately
    // rather than returning to the outer loop and validating it again.
    while next<b.len(){
     if b[next]==0x5a {
      if let Some(size)=body(b,next){
       if size<=b.len()-next {
        let end=next+size-2;
        if crc(&b[next..end])==u16::from_be_bytes([b[end],b[end+1]]){
         emit(next,size)?;start=next+size;break;
        }
       }
      }
     }
     next+=1;
    }
    if next==b.len(){break}continue
   }
   if valid(b,start){emit(start,total)?;start+=total}
   else{start+=1}
 }
 Some(start)
}
fn scan(b:&[u8],pairs:&mut [i32])->Option<i32>{
 if pairs.len()<1026{return None}
 let mut count=0usize;
 let consumed=visit_frames(b,|start,total|{
   pairs.get_mut(count*2..count*2+2)?.copy_from_slice(&[start as i32,total as i32]);
   count+=1;Some(())
 })?;
 Some(((count as i32)<<16)|consumed as i32)
}
// SAFETY: JNI checks array capacity and supplies separate arrays, exclusively during call.
#[unsafe(no_mangle)] pub unsafe extern "C" fn scan_frames(b:*const u8,n:usize,p:*mut i32,m:usize)->i32{
 if b.is_null()||p.is_null()||n>MAX||m!=1026{return -1}
 scan(unsafe{core::slice::from_raw_parts(b,n)},unsafe{core::slice::from_raw_parts_mut(p,m)}).unwrap_or(-1)
}
#[cfg(test)]mod tests{use super::*;
fn frame()->Vec<u8>{let mut b=vec![0x5a,0,3,0,1,8];b.extend(crc(&b).to_be_bytes());b}
#[test]fn crc_known(){assert_eq!(crc(b"123456789"),0x31c3);}
#[test]fn fragmented_noise(){let f=frame();let mut p=[0;1026];assert_eq!(scan(&f[..5],&mut p),Some(0));let mut b=vec![0x5a,0x0f,0xff,0];b.extend(&f);b.extend(&f);b.push(0x5a);assert_eq!(scan(&b,&mut p),Some((2<<16)|20));assert_eq!(p[..4],[4,8,12,8]);}
#[test]fn max_batch(){let mut p=[0;1026];let f=frame();let b=f.repeat(512);assert_eq!(scan(&b,&mut p),Some((512<<16)|4096));assert_eq!(scan(&[0;MAX+1],&mut p),None);}
#[test]fn recovered_frames_match_original_traversal(){
 fn reference(b:&[u8],mut emit:impl FnMut(usize,usize))->usize {
  let mut start=0;
  while start<b.len(){
   while start<b.len()&&b[start]!=0x5a{start+=1}
   if b.len()-start<4{break}
   let Some(total)=body(b,start) else {start+=1;continue};
   if b.len()-start<total {
    let mut next=start+1;while next<b.len()&&(b[next]!=0x5a||!valid(b,next)){next+=1}
    if next==b.len(){break}start=next;continue
   }
   if valid(b,start){emit(start,total);start+=total}else{start+=1}
  }
  start
 }
 let f=frame();let mut bad=f.clone();bad[5]^=1;
 let mut seed=13u32;
 for count in [0,1,3,12,40] {
  let mut data=vec![0x5a,0x0f,0xff,0];
  for _ in 0..count {
   seed=seed.wrapping_mul(1664525).wrapping_add(1013904223);
   data.extend([0x5a,0x0f,0xff,(seed>>24) as u8]);data.extend(&bad);data.extend(&f);
  }
  data.extend(&f);data.extend(&f[..5]);
  for len in 0..=data.len(){
   let mut expected=Vec::new();let mut actual=Vec::new();
   let consumed=reference(&data[..len],|at,size|expected.push((at,size)));
   assert_eq!(visit_frames(&data[..len],|at,size|{actual.push((at,size));Some(())}),Some(consumed));
   assert_eq!(actual,expected);
  }
 }
}
#[test]fn rejects_bad_crc(){let mut f=frame();f[4]^=0xff;let mut p=[0;1026];assert_eq!(scan(&f,&mut p),Some(8));}
}

// A bounded daily preference state: same civil day replaces its sole vote;
// missed weeks decay, stale/backward date resets. No Android/identity data.
fn learn_habit(day:i32,today:i32,mode:i32,v:&mut [f32])->bool {
 if v.len()!=6||today<0||!(0..3).contains(&mode)||v.iter().any(|&x|!x.is_finite()||!(0.0..=7.0).contains(&x)){return false}
 let gap=today as i64-day as i64;
 let mut base=[0.0f32;3];
 if day>=0&&(0..=28).contains(&gap){
   for i in 0..3 {base[i]=if gap==0{v[i]}else{v[i+3]};}
   if gap>0{for _ in 0..((gap-1)/7){for x in &mut base{*x*=0.85f32;}}}
 }
 for i in 0..3{v[i]=base[i];v[i+3]=base[i]*0.85f32+if i==mode as usize{1.0}else{0.0};}
 true
}
#[unsafe(no_mangle)]pub unsafe extern "C" fn learn_noise_habit(day:i32,today:i32,mode:i32,state:*mut f32,n:usize)->i32{
 if state.is_null()||n!=6{return -1}
 if learn_habit(day,today,mode,unsafe{core::slice::from_raw_parts_mut(state,n)}){0}else{-1}
}
#[cfg(test)]mod habit_tests{
 use super::*;
 #[test]fn last_manual_vote_same_day_and_stale_reset(){
  let mut v=[0.0;6];assert!(learn_habit(-1,10,1,&mut v));assert!(learn_habit(10,10,2,&mut v));assert_eq!(v,[0.,0.,0.,0.,0.,1.]);
  assert!(learn_habit(10,11,2,&mut v));assert_eq!(v[5],1.85);
  assert!(learn_habit(11,40,0,&mut v));assert_eq!(v,[0.,0.,0.,1.,0.,0.]);
  assert!(learn_habit(40,39,1,&mut v));assert_eq!(v,[0.,0.,0.,0.,1.,0.]);
 }
 #[test]fn malformed_does_not_mutate(){let mut v=[0.0;6];assert!(!learn_habit(0,1,3,&mut v));assert_eq!(v,[0.;6]);}
}

// Index the validated TLVs of a single complete frame. Preserve LinkedHashMap's
// first-insertion order and last value for duplicate parameter types. No heap.
fn visit_tlvs(frame: &[u8], mut write: impl FnMut(usize, usize, usize, usize) -> Option<()>) -> Option<usize> {
    if frame.len() < 8 || frame.len() > MAX || frame[0] != 0x5a
        || body(frame, 0) != Some(frame.len()) {
        return None;
    }
    let mut seen = [u16::MAX; 256];
    let mut cursor = 6;
    let end = frame.len() - 2;
    let mut count = 0;
    while cursor < end {
        if end - cursor < 2 { return None; }
        let typ = frame[cursor] as usize;
        let len = frame[cursor+1] as usize;
        let start = cursor + 2;
        if len > end - start { return None; }
        let slot = if seen[typ] == u16::MAX {
            let s = count;
            seen[typ] = s as u16;
            count += 1;
            s
        } else { seen[typ] as usize };
        write(slot, typ, start, len)?;
        cursor = start + len;
    }
    Some(count)
}

fn index_tlvs(frame: &[u8], out: &mut [i32]) -> Option<usize> {
    if out.len() != 768 { return None; }
    visit_tlvs(frame, |slot, typ, start, len| {
        out.get_mut(slot*3..slot*3+3)?.copy_from_slice(&[typ as i32, start as i32, len as i32]);
        Some(())
    })
}

// SAFETY: C supplies exclusive bounded output storage and a separate valid frame;
// no memory is retained across the call. The caller discards the output on error.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn index_frame_tlvs(b: *const u8, n: usize, out: *mut i32, m: usize) -> i32 {
    if b.is_null() || out.is_null() || !(8..=MAX).contains(&n) || m != 768 { return -1; }
    index_tlvs(unsafe { core::slice::from_raw_parts(b, n) },
        unsafe { core::slice::from_raw_parts_mut(out, m) }).map_or(-1, |n| n as i32)
}

#[cfg(test)]
mod tlv_tests {
    use super::*;
    fn make(tlvs: &[u8]) -> Vec<u8> {
        let mut b = vec![0x5a, 0, 0, 0, 1, 8];
        b[1..3].copy_from_slice(&((3 + tlvs.len()) as u16).to_be_bytes());
        b.extend(tlvs);
        b.extend(crc(&b).to_be_bytes());
        b
    }

    #[test]
    fn duplicate_parameters_keep_order_and_replace_value() {
        let b = make(&[3,1,9,1,0,3,2,4,5]);
        let mut out = [0;768];
        assert_eq!(index_tlvs(&b, &mut out), Some(2));
        assert_eq!(&out[..6], &[3,13,2,1,11,0]);
    }
    #[test]
    fn exhaustive_types_and_zero_length() {
        let data: Vec<u8> = (0..=255u8).flat_map(|t| [t,0]).collect();
        let mut out = [0;768];
        assert_eq!(index_tlvs(&make(&data), &mut out), Some(256));
        for (i, slot) in out.chunks_exact(3).enumerate() {
            assert_eq!(slot, &[i as i32, (8+i*2) as i32,0]);
        }
    }
    #[test]
    fn rejects_partial_and_bad_envelope() {
        let mut out = [0;768];
        for t in [&[1][..], &[1,2,9][..]] { assert_eq!(index_tlvs(&make(t), &mut out),None); }
        let mut b = make(&[1,0]); b[2] ^= 1;
        assert_eq!(index_tlvs(&b,&mut out),None);
        assert_eq!(index_tlvs(&[],&mut out),None);
        assert_eq!(index_tlvs(&[0;MAX+1],&mut out),None);
    }
    #[test]
    fn malformed_generated_frames_do_not_panic_or_escape_bounds() {
        let mut out = [0;768];
        let mut seed = 9u32;
        for n in 0..=4093 {
            let tlvs: Vec<u8> = (0..n).map(|_|{seed=seed.wrapping_mul(1664525).wrapping_add(1013904223);(seed>>24) as u8}).collect();
            let f = make(&tlvs);
            if let Some(num) = index_tlvs(&f,&mut out) {
                assert!(num<=256);
                for x in out[..num*3].chunks_exact(3) {assert!((0..256).contains(&x[0]));assert!(x[1]>=8&&x[1]+x[2]<=f.len() as i32-2);}
            }
        }
    }
}

// One RFCOMM read batch: scan/check CRC and index valid TLVs before returning
// to Kotlin. The original stream resynchronization and consumed boundary are
// identical; CRC-valid malformed TLVs are consumed but do not emit a packet.
// Output records [frameStart, frameSize, uniqueParamCount, packedParams...];
// each param is [absolute value offset (upper16), type (8), length (8)].
// At worst every two wire bytes yield one int, plus three ints per >=8-byte
// envelope, so 2052 ints covers the 4101-byte receive buffer.
const PACKET_WORDS:usize=2052;
fn scan_packets(b:&[u8],out:&mut[i32])->Option<i32>{
    if b.len()>MAX||out.len()!=PACKET_WORDS{return None;}
    let mut cursor=0usize;
    let consumed=visit_frames(b,|start,size|{
        let header=cursor;
        // A frame has at most (size-8)/2 distinct parameters. Reserve
        // its worst-case footprint before writing; no partial output is
        // committed for malformed TLVs. The next valid frame overwrites it.
        let max_words=3+(size-8)/2;
        if max_words>out.len()-header{return None;}
        let Some(count)=visit_tlvs(b.get(start..start+size)?,|slot,typ,offset,len|{
            *out.get_mut(header+3+slot)?=(((start+offset) as i32)<<16)|((typ as i32)<<8)|(len as i32);
            Some(())
        }) else{return Some(());};
        out[header]=start as i32;
        out[header+1]=size as i32;
        out[header+2]=count as i32;
        cursor=header+3+count;
        Some(())
    })?;
    Some(((cursor as i32)<<16)|consumed as i32)
}

/// SAFETY: JNI supplies distinct, bounded input/output arrays exclusively
/// for this call. No data is retained and no heap allocation is performed.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn scan_frame_packets(b:*const u8,n:usize,out:*mut i32,m:usize)->i32{
    if b.is_null()||out.is_null()||n>MAX||m!=PACKET_WORDS{return -1;}
    scan_packets(unsafe{core::slice::from_raw_parts(b,n)},unsafe{core::slice::from_raw_parts_mut(out,m)}).unwrap_or(-1)
}
#[cfg(test)]
mod packet_batch_tests{
    use super::*;
    fn make(command:u16,tlvs:&[u8])->Vec<u8>{
        let mut b=vec![0x5a,0,0,0,(command>>8) as u8,command as u8];
        b[1..3].copy_from_slice(&((3+tlvs.len()) as u16).to_be_bytes());
        b.extend(tlvs);b.extend(crc(&b).to_be_bytes());b
    }
    #[test]fn one_batch_duplicate_offsets_skip_malformed_and_keep_partial(){
        let good=make(0x0108,&[3,1,9,1,0,3,2,4,5]);
        let invalid=make(0x0108,&[1,2,9]);
        let suffix=make(0x2b04,&[]);
        let mut bytes=vec![0x5a,0x0f,0xff,0];
        bytes.extend(&good);bytes.extend(&invalid);bytes.extend(&suffix);bytes.extend(&good[..4]);
        let mut out=[0;PACKET_WORDS];
        let consumed=bytes.len()-4;
        let v=scan_packets(&bytes,&mut out).unwrap();
        assert_eq!((v&0xffff) as usize,consumed);
        assert_eq!(v>>16,8);
        assert_eq!(&out[..8],&[4,good.len() as i32,2,((4+13)<<16)|(3<<8)|2,((4+11)<<16)|(1<<8),
            (4+good.len()+invalid.len()) as i32,suffix.len() as i32,0]);
    }
    #[test]fn fused_batch_matches_two_stage_reference_for_fragments(){
        let good=make(0x0108,&[1,0,2,1,9,1,1,8]);
        let malformed=make(0x0108,&[2,3,1]);
        let mut bad_crc=good.clone();bad_crc[4]^=1;
        let mut bytes=vec![0x5a,0x0f,0xff,0];
        bytes.extend(&good);bytes.extend(&malformed);bytes.extend(&bad_crc);
        bytes.extend(make(0x2b04,&[]));bytes.extend(&good);
        for len in 0..=bytes.len(){
            let b=&bytes[..len];
            let mut pairs=[0;1026];let found=scan(b,&mut pairs).unwrap();
            let mut expected=Vec::new();let mut tlvs=[0;768];
            for pair in pairs[..(found>>16) as usize*2].chunks_exact(2){
                let start=pair[0] as usize;let size=pair[1] as usize;
                if let Some(count)=index_tlvs(&b[start..start+size],&mut tlvs){
                    expected.extend([pair[0],pair[1],count as i32]);
                    for param in tlvs[..count*3].chunks_exact(3){
                        expected.push(((start as i32+param[1])<<16)|(param[0]<<8)|param[2]);
                    }
                }
            }
            let mut out=[0;PACKET_WORDS];let packed=scan_packets(b,&mut out).unwrap();
            assert_eq!(packed&0xffff,found&0xffff);
            assert_eq!(packed>>16,expected.len() as i32);
            assert_eq!(&out[..expected.len()],expected.as_slice());
        }
    }
    #[test]fn malformed_partial_index_does_not_commit_or_leak_into_next_frame(){
        let bad=make(0x0108,&[1,1,7,2,0,3,4,9]);
        let good=make(0x2b04,&[5,1,8,5,0]);
        let mut bytes=bad.clone();bytes.extend(&good);
        let mut out=[-1;PACKET_WORDS];
        assert_eq!(scan_packets(&bytes,&mut out),Some((4<<16)|bytes.len() as i32));
        assert_eq!(&out[..4],&[bad.len() as i32,good.len() as i32,1,
            (((bad.len()+11) as i32)<<16)|(5<<8)]);
        let mut only_bad=[-1;PACKET_WORDS];
        assert_eq!(scan_packets(&bad,&mut only_bad),Some(bad.len() as i32));
    }
    #[test]fn maximum_zero_length_packet_batch_fits(){
        let frame=make(0x0108,&[]);
        let mut out=[0;PACKET_WORDS];
        let data=frame.repeat(512);
        assert_eq!(scan_packets(&data,&mut out),Some((1536<<16)|4096));
        assert_eq!(&out[1533..1536],&[4088,8,0]);
        assert_eq!(scan_packets(&[0;MAX+1],&mut out),None);
        assert_eq!(scan_packets(&[],&mut out[..2051]),None);
    }
    #[test]fn large_unique_tlv_frames_fit_bound(){
        let tlvs:Vec<u8>=(0..=255u8).flat_map(|t|[t,0]).collect();
        let f=make(0x0108,&tlvs);
        let data=f.repeat(7);
        let mut out=[0;PACKET_WORDS];
        assert_eq!(scan_packets(&data,&mut out),Some((7*259<<16)|data.len() as i32));
    }
}

// Complete an outgoing frame from its already bounded, ordered TLV payload.
// Validate every TLV before touching the envelope, then write header and CRC.
// The input allocation is owned by Kotlin, so one frame buffer is sufficient.
fn complete_frame(frame:&mut[u8],command:i32)->bool{
    if !(8..=MAX).contains(&frame.len()) || !(0..=0xffff).contains(&command){return false;}
    let end=frame.len()-2;
    let mut pos=6;
    let mut seen=[false;256];
    while pos<end{
        if end-pos<2{return false;}
        let typ=frame[pos] as usize;let len=frame[pos+1] as usize;
        if seen[typ]||len>end-pos-2{return false;}
        seen[typ]=true;pos+=2+len;
    }
    let body=(frame.len()-5) as u16;
    frame[0]=0x5a;frame[1..3].copy_from_slice(&body.to_be_bytes());frame[3]=0;
    frame[4..6].copy_from_slice(&(command as u16).to_be_bytes());
    let checksum=crc(&frame[..end]);
    frame[end..].copy_from_slice(&checksum.to_be_bytes());
    true
}
// SAFETY: JNI passes a local frame buffer exclusively for this bounded call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn complete_outgoing_frame(frame:*mut u8,n:usize,command:i32)->i32{
    if frame.is_null()||!(8..=MAX).contains(&n){return -1;}
    if complete_frame(unsafe{core::slice::from_raw_parts_mut(frame,n)},command){0}else{-1}
}
#[cfg(test)]
mod encoder_tests{
    use super::*;
    #[test]fn wire_example_and_read_request(){
        let mut write=[0;11];write[6..9].copy_from_slice(&[1,1,1]);
        assert!(complete_frame(&mut write,0x2b10));
        assert_eq!(write,[0x5a,0,6,0,0x2b,0x10,1,1,1,0xa9,0x56]);
        let mut read=[0;12];read[6..10].copy_from_slice(&[1,0,2,0]);
        assert!(complete_frame(&mut read,0x2b11));assert!(valid(&read,0));
        let mut params=[0;768];assert_eq!(index_tlvs(&read,&mut params),Some(2));
    }
    #[test]fn largest_legal_frame_with_unique_types(){
        let mut f=vec![0;MAX];let mut p=6;let end=MAX-2;let mut t=0u8;
        while p<end{
            let len=(end-p-2).min(255);
            f[p]=t;f[p+1]=len as u8;p+=2+len;t+=1;
        }
        assert!(complete_frame(&mut f,0xffff));assert!(valid(&f,0));
        assert_eq!(body(&f,0),Some(MAX));
    }
    #[test]fn validation_is_transactional(){
        for mut f in [vec![0;7],vec![0;MAX+1],vec![0;9],vec![0,0,0,0,0,0,1,2,9,0,0],
                      vec![0,0,0,0,0,0,1,0,1,0,0,0]] {
            let before=f.clone();assert!(!complete_frame(&mut f,1));assert_eq!(f,before);
        }
        let mut f=[0;8];assert!(!complete_frame(&mut f,-1));assert_eq!(f,[0;8]);
    }
}

// Fixed numeric report state. Zero encodes unavailable; 1..256 encode byte
// values 0..255. Original Android battery/session identity stays managed.
const BAT_MASK:i64=(1i64<<39)-1;
#[unsafe(no_mangle)]
pub extern "C" fn merge_battery_report(old:i64,global:i32,levels:i32,charging:i32)->i64{
    if !(0..=BAT_MASK).contains(&old)||!(-1..=255).contains(&global)||
       !(-1..=0x00ff_ffff).contains(&levels)||!(0..=63).contains(&charging){return -1;}
    for i in 0..4{if (old>>(9*i))&511>256{return -1;}}
    // Low three bits of charging are presence flags, high three are values.
    let present=charging&7;let values=(charging>>3)&7;
    if values&!present!=0{return -1;}
    let mut result=old;
    if global>=0{result=(result&!(511i64<<27))|((global as i64+1)<<27);}
    if levels>=0{
        for i in 0..3 {
            let v=(levels>>(8*i))&255;
            let encoded=if (1..=100).contains(&v){v+1}else{0};
            result=(result&!(511i64<<(9*i)))|((encoded as i64)<<(9*i));
        }
    }
    for i in 0..3{
        if present&(1<<i)!=0{
            result=(result&!(1i64<<(36+i)))|((((values>>i)&1)as i64)<<(36+i));
        }
    }
    result
}
// Signed gesture options including -1 ("off") remain distinct from absent.
#[unsafe(no_mangle)]
pub extern "C" fn decode_numeric_report(kind:i32,a:i32,b:i32,c:i32)->i32 {
    if kind==0{
        return if (-128..=127).contains(&a)&&(0..=255).contains(&b){(a+128)|(b<<8)}else{-1};
    }
    if !(1..=3).contains(&kind)||[a,b,c].iter().any(|&x|!(-129..=127).contains(&x)){return -1;}
    let found=if kind==1{a!=-129||b!=-129||c!=-129}else{a!=-129||b!=-129};
    if !found{return -2;}
    let last=if kind==3{-129}else{c};
    (a+129)|((b+129)<<9)|((last+129)<<18)
}
// All one-turn timing, user-choice precedence and consent-dependent claim
// decisions live in original Rust. Address equality, Android clock/consent
// reads, flow publication, writer lock and Bluetooth socket ownership stay managed.
#[unsafe(no_mangle)]
pub extern "C" fn smart_turn_policy(op:i32,flags:i32,seen:i32,mode:i32,now:i64,until:i64,chosen_at:i64)->i32{
    if !(0..=31).contains(&flags)||!(-1..=255).contains(&seen)||!(-1..=255).contains(&mode)||now<0{return -1;}
    let same=flags&1!=0;let claimed=flags&2!=0;let choice_matches=flags&4!=0;let enabled=flags&8!=0;let seen_known=flags&16!=0;
    let open=same&&!claimed&&now<=until;
    match op{
        0=>if choice_matches&&now.checked_sub(chosen_at).is_some_and(|gap|(0..=30_000).contains(&gap)){1}else{2},
        1=>if !same||claimed{0}else if !seen_known{3}else if seen!=mode{4}else{0},
        2=>if !enabled{1}else if open{5}else{0},
        3=>if open{5}else{0},
        4=>if same&&claimed{5}else{0},
        5=>if same{1}else{0},
        _=>-1
    }
}
#[unsafe(no_mangle)]
pub extern "C" fn expected_noise_habit(day:i32,today:i32,a:f32,b:f32,c:f32)->i32 {
    let age=today as i64-day as i64;
    if [a,b,c].iter().any(|v|!v.is_finite()||!(0.0..=7.0).contains(v)){return -2;}
    if day<0||!(0..=28).contains(&age){return -1;}
    let total=(a+b)+c;
    let (mode,best)=if a>=b&&a>=c{(0,a)}else if b>=c{(1,b)}else{(2,c)};
    if total>=2.5&&best/total>=0.75{mode}else{-1}
}
#[cfg(test)]
mod report_domain_tests {
    use super::*;
    #[test]fn battery_merge_partial_and_invalid(){
        let old=(76i64<<27)|(81<<0)|(71<<9)|(61<<18)|(1i64<<36);
        let r=merge_battery_report(old,-1,0|(40<<8)|(101<<16),2|(2<<3));
        assert_eq!(r&511,0);assert_eq!((r>>9)&511,41);assert_eq!((r>>18)&511,0);
        assert_eq!((r>>27)&511,76);assert_eq!((r>>36)&7,3);
        assert_eq!(merge_battery_report(old,-1,-1,0),old);
        assert_eq!(merge_battery_report(old,-1,-1,8),-1);
        assert_eq!(merge_battery_report(511,0,-1,0),-1);
    }
    #[test]fn signed_report_and_missing(){
        assert_eq!(decode_numeric_report(0,-1,255,0),127|(255<<8));
        assert_eq!(decode_numeric_report(1,-129,-129,-1),128<<18);
        assert_eq!(decode_numeric_report(2,-129,-129,-1),-2);
        assert_eq!(decode_numeric_report(3,2,-129,4),131);
        assert_eq!(decode_numeric_report(1,128,0,0),-1);
    }
    #[test]fn turn_choice_and_consent(){
        assert_eq!(smart_turn_policy(0,4,-1,-1,30_000,0,0),1);
        assert_eq!(smart_turn_policy(0,4,-1,-1,30_001,0,0),2);
        assert_eq!(smart_turn_policy(2,9,-1,-1,60_000,60_000,0),5);
        assert_eq!(smart_turn_policy(2,9,-1,-1,60_001,60_000,0),0);
        assert_eq!(smart_turn_policy(2,1,-1,-1,0,1000,0),1);
        assert_eq!(smart_turn_policy(1,17,1,2,10,1000,0),4);
        assert_eq!(smart_turn_policy(1,19,1,2,10,1000,0),0);
        assert_eq!(expected_noise_habit(0,28,3.0,0.0,0.0),0);
        assert_eq!(expected_noise_habit(0,29,3.0,0.0,0.0),-1);
        assert_eq!(expected_noise_habit(0,0,f32::NAN,0.0,0.0),-2);
    }
}

// One compact diagnosis at RFCOMM termination. No identities, lengths,
// contents or exception text leave the platform adapter.
#[unsafe(no_mangle)]
pub extern "C" fn link_end_status(bytes_seen: u8, packets_seen: u8, io_error: u8) -> i32 {
    match (bytes_seen, packets_seen, io_error) {
        (0, 0, 0..=1) => 1,
        (1, 0, 0..=1) => 2,
        (1, 1, 0) => 3,
        (1, 1, 1) => 4,
        _ => 0,
    }
}

#[test]
fn distinguish_empty_incomplete_and_live_link_termination() {
    for failed in [0, 1] {
        assert_eq!(link_end_status(0, 0, failed), 1);
        assert_eq!(link_end_status(1, 0, failed), 2);
        assert_eq!(link_end_status(0, 1, failed), 0);
    }
    assert_eq!(link_end_status(1, 1, 0), 3);
    assert_eq!(link_end_status(1, 1, 1), 4);
    assert_eq!(link_end_status(1, 1, 2), 0);
}


// Generate one 10 ms stereo block, preserving the existing 44.1 kHz chirp,
// silent interval, channel selection and caller-owned gain. No audio I/O.
#[cfg(not(test))]
fn chirp_sin(x:f64)->f64 {
    unsafe extern "C" { #[link_name="sin"] fn c_sin(x:f64)->f64; }
    // SAFETY: libm sine accepts every finite input and retains no pointer.
    unsafe { c_sin(x) }
}
#[cfg(test)]
fn chirp_sin(x:f64)->f64 {x.sin()}

const CHIRP_FRAMES:usize=441;
fn chirp_block(out:&mut [i16],start:i64,side:i32,gain:f32)->bool{
    if out.len()!=2*CHIRP_FRAMES || start<0 || start.checked_add(CHIRP_FRAMES as i64).is_none()
        || !(0..=2).contains(&side) || !gain.is_finite() || !(0.0..=0.85).contains(&gain){return false;}
    // Entire blocks inside the chirp's silent tail need no per-sample
    // phase or channel work. The end bound excludes the next period.
    let phase = start % 8820;
    if phase >= 6174 && phase <= 8820 - CHIRP_FRAMES as i64 {
        out.fill(0);
        return true;
    }
    let rate=44100.0;
    for (i,frame) in out.chunks_exact_mut(2).enumerate(){
        let sample=start+i as i64;
        let pos=(sample%8820) as f64/8820.0;
        let freq=2400.0+1000.0*pos;
        let v=if pos<0.7 {
            (chirp_sin(2.0*core::f64::consts::PI*freq*sample as f64/rate)*32767.0*gain as f64) as i16
        }else{0};
        frame[0]=if side!=1{v}else{0};
        frame[1]=if side!=0{v}else{0};
    }
    true
}

/// SAFETY: JNI supplies a private, aligned writable block of exactly len i16s.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn generate_chirp(out:*mut i16,len:usize,start:i64,side:i32,gain:f32)->i32{
    if out.is_null()||!out.is_aligned()||len!=2*CHIRP_FRAMES{return -1;}
    if chirp_block(unsafe{core::slice::from_raw_parts_mut(out,len)},start,side,gain){0}else{-1}
}

#[cfg(test)]
mod chirp_tests{
    use super::*;
    #[test] fn channel_silence_and_gain(){
        let mut both=[0i16;882];let mut left=both;let mut right=both;
        assert!(chirp_block(&mut both,0,2,0.35));
        assert!(chirp_block(&mut left,0,0,0.35));
        assert!(chirp_block(&mut right,0,1,0.35));
        assert!(both.iter().any(|&v|v!=0));
        for i in 0..441{
            assert_eq!(both[2*i],both[2*i+1]);
            assert_eq!(left[2*i],both[2*i]);assert_eq!(left[2*i+1],0);
            assert_eq!(right[2*i],0);assert_eq!(right[2*i+1],both[2*i+1]);
            assert!((both[2*i] as i32).abs()<=11469);
        }
        assert!(chirp_block(&mut both,6174,2,0.85));
        assert!(both.iter().all(|&v|v==0));
    }
    #[test] fn silent_block_fast_path_matches_original_at_period_edges(){
        for start in [0,5733,6173,6174,6175,8378,8379,8380,8819,8820,
                      14994,17199,i64::MAX-441] {
            for side in 0..=2 {
                for gain in [0.0f32,0.35,0.85] {
                    let mut actual=[7i16;882];
                    let mut expected=[0i16;882];
                    for (i,frame) in expected.chunks_exact_mut(2).enumerate(){
                        let sample=start+i as i64;
                        let pos=(sample%8820) as f64/8820.0;
                        let freq=2400.0+1000.0*pos;
                        let v=if pos<0.7 {
                            (chirp_sin(2.0*core::f64::consts::PI*freq*sample as f64/44100.0)*32767.0*gain as f64) as i16
                        }else{0};
                        frame[0]=if side!=1{v}else{0};
                        frame[1]=if side!=0{v}else{0};
                    }
                    assert!(chirp_block(&mut actual,start,side,gain));
                    assert_eq!(actual,expected,"start={start} side={side} gain={gain}");
                }
            }
        }
    }
    #[test] fn invalid_parameters_do_not_mutate(){
        let mut out=[7i16;882];
        for (start,side,gain) in [(-1,2,0.35),(i64::MAX,2,0.35),(0,3,0.35),(0,2,f32::NAN),(0,2,0.86)]{
            assert!(!chirp_block(&mut out,start,side,gain));
            assert_eq!(out,[7;882]);
        }
        assert!(!chirp_block(&mut out[..881],0,2,0.35));
    }
}


// Match the existing model catalog in insertion order, longest key wins.
// ASCII normalization matches the JVM; non-ASCII names deliberately fall back.
// Returns key index, -1 for no match, -2 for unsupported or invalid input.
fn profile_key(name:&[u16],keys:&[u16])->i32{
    if name.len()>256 || keys.is_empty() || keys.len()>4096 ||
        name.iter().any(|&c|c>127) {return -2;}
    let mut normalized=[0u16;256];
    let mut n=0;
    for &c in name {
        if (c as u8).is_ascii_alphanumeric(){
            normalized[n]=(c as u8).to_ascii_lowercase() as u16;n+=1;
        }
    }
    let mut best=-1;
    let mut length=0;
    for (i,k) in keys.split(|&c|c==124).enumerate(){
        if i>=128 || k.is_empty() || k.len()>128 ||
            k.iter().any(|&c|!matches!(c,48..=57|97..=122)){return -2;}
        if k.len()>length && normalized[..n].windows(k.len()).any(|w|w==k){
            best=i as i32;length=k.len();
        }
    }
    best
}

/// SAFETY: both pointers are synchronous JNI borrows of initialized UTF-16.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn match_profile_key(name:*const u16,n:usize,keys:*const u16,k:usize)->i32{
    if name.is_null()||keys.is_null()||!name.is_aligned()||!keys.is_aligned()||n>256||k>4096{return -2;}
    profile_key(unsafe{core::slice::from_raw_parts(name,n)},unsafe{core::slice::from_raw_parts(keys,k)})
}
#[cfg(test)]
mod profile_tests{
    use super::*;
    fn check(name:&str,keys:&str)->i32{
        profile_key(&name.encode_utf16().collect::<Vec<_>>(),&keys.encode_utf16().collect::<Vec<_>>())
    }
    #[test]fn longest_and_first_tie(){
        assert_eq!(check("HUAWEI Free-Buds 5i","freebuds5|freebuds5i|freebuds5i"),1);
        assert_eq!(check("FREE BUDS PRO 4","freebudspro|freebudspro4"),1);
        assert_eq!(check("foo bar","bar|foo"),0);
        assert_eq!(check("Unknown","freebuds5"),-1);
        assert_eq!(check("","freebuds5"),-1);
    }
    #[test]fn unsupported_and_invalid(){
        for keys in ["","a||b","a|","A","a-","a|é"]{assert_eq!(check("a",keys),-2);}
        assert_eq!(check("Ｆreebuds","freebuds"),-2);
        assert_eq!(check(&"a".repeat(257),"a"),-2);
        assert_eq!(check("a",&["a";129].join("|")),-2);
        assert_eq!(check("a",&"a".repeat(129)),-2);
    }
}
