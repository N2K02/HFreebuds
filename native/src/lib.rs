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
fn scan(b:&[u8],pairs:&mut [i32])->Option<i32>{
 if b.len()>MAX||pairs.len()<1026{return None}
 let mut start=0usize;let mut count=0usize;
 while start<b.len(){
   while start<b.len()&&b[start]!=0x5a{start+=1}
   if b.len()-start<4{break}
   let Some(total)=body(b,start) else {start+=1;continue};
   if b.len()-start<total {
    let mut next=start+1;while next<b.len()&&(b[next]!=0x5a||!valid(b,next)){next+=1}
    if next==b.len(){break}start=next;continue
   }
   if valid(b,start){pairs[count*2]=start as i32;pairs[count*2+1]=total as i32;count+=1;start+=total}
   else{start+=1}
 }
 Some(((count as i32)<<16)|(start as i32))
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
