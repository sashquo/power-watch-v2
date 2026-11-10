export async function boundedText(request,maxBytes) {
  if(Number(request.headers.get('Content-Length')??0)>maxBytes)throw new Error('payload_too_large');
  if(!request.body)return '';
  const reader=request.body.getReader(),chunks=[];let size=0;
  try {
    while(true) {
      const {value,done}=await reader.read();if(done)break;
      size+=value.length;if(size>maxBytes){await reader.cancel();throw new Error('payload_too_large');}chunks.push(value);
    }
    const merged=new Uint8Array(size);let offset=0;for(const chunk of chunks){merged.set(chunk,offset);offset+=chunk.length;}
    return new TextDecoder().decode(merged);
  } finally {reader.releaseLock();}
}
