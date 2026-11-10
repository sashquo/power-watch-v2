// D1 permits 100 bound parameters per statement. Tables/columns are constants from source.
export function inserts(env,table,columns,rows,suffix='') {
  const statements=[],size=Math.floor(100/columns.length);
  for(let i=0;i<rows.length;i+=size) {
    const chunk=rows.slice(i,i+size),tuple=`(${columns.map(()=>'?').join(',')})`;
    statements.push(env.DB.prepare(`INSERT INTO ${table}(${columns.join(',')}) VALUES ${chunk.map(()=>tuple).join(',')} ${suffix}`).bind(...chunk.flat()));
  }
  return statements;
}
