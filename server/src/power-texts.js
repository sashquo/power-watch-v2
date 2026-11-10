export const POWER_OFF_TEXTS=Object.freeze(['Світла немає']);
export const POWER_ON_TEXTS=Object.freeze(['Світло є']);
export function powerText(state){return state==='POWER_ON'?'Світло є':'Світла немає';}
