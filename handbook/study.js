const slider=document.querySelector('#copies');
if(slider){
  function draw(){
    const n=Number(slider.value), last=3*(n-1);
    document.querySelector('#quantity').textContent=n;
    document.querySelector('#measure').textContent='Last offset '+last+' blocks · Span '+(last+1)+' blocks';
    const row=document.querySelector('#row'), w=51*(n-1)+34,h=24*(n-1)+113;
    const k=Math.min(1.2,225/h);
    row.setAttribute('transform','translate('+((450-w*k)/2)+' '+((250-h*k)/2+105*k)+') scale('+k+')');
    row.replaceChildren();
    for(let i=0;i<n;i++){
      const p=document.createElementNS('http://www.w3.org/2000/svg','use');
      p.setAttribute('href','#column');p.setAttribute('x',51*i);p.setAttribute('y',24*i);row.append(p);
    }
  }
  slider.addEventListener('input',draw);draw();
}
