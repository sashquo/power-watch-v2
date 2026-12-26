import {readFileSync,writeFileSync} from 'node:fs';
const output = new URL('../../docs/openapi.json', import.meta.url);
const spec = JSON.parse(readFileSync(output, 'utf8'));
const ref = name => ({$ref:'#/components/schemas/' + name});
const text = {type:'string'};
const time = {type:'string',format:'date-time'};
const nullable = {type:['number','null'],minimum:0};
const object = properties => ({type:'object',properties});
const param = (name,schema) => ({name,in:'query',required:false,schema});
const get = (summary,schema,parameters) => ({
  summary,parameters,responses:{
    200:{description:'Success',content:{'application/json':{schema}}},
    400:{description:'Invalid range, page size or cursor',content:{'application/json':{schema:ref('Error')}}},
    401:{description:'Unauthorized',content:{'application/json':{schema:ref('Error')}}},
    500:{description:'Internal error',content:{'application/json':{schema:ref('Error')}}}
  }
});

const array = items => ({type:'array',items});
const map = additionalProperties => ({type:'object',additionalProperties});
const strings = names => Object.fromEntries(names.split(' ').map(name=>[name,text]));
const numbers = names => Object.fromEntries(names.split(' ').map(name=>[name,{type:['number','null']}]));
const times = names => Object.fromEntries(names.split(' ').map(name=>[name,ecoTime]));
const bool = {type:'boolean'};
const count = {type:'integer',minimum:0};
const ecoTime = {type:['string','null'],format:'date-time'};
const ecoDevice = {const:'delta-3-max'};
const ecoSource = {enum:['rest','mqtt']};
const ecoClock = {enum:['vendor','received']};
const ecoRange = {from:time,to:time};
const ecoScalar = {type:['number','boolean','null']};
const ecoParams = [param('device_id',ecoDevice),param('from',time),param('to',time)];
const ecoPageParams = [...ecoParams,param('limit',{type:'integer',minimum:1,maximum:50,default:50}),param('cursor',text)];
const ecoResponse = fields => object({api_version:{const:1},mode:{const:'shadow'},device_id:ecoDevice,...fields});
const ecoPage = schema => ecoResponse({...ecoRange,items:array(schema),next_cursor:{type:['string','null']}});
const load = {average_w:nullable,peak_w:nullable,coverage_seconds:{type:'number',minimum:0}};
const ecoStats = {
  ...times('from to'),samples:count,energy_wh:nullable,energy_kwh:nullable,load:object(load),
  input:object({...load,energy_wh:nullable}),
  discharge:object(numbers('average_w charge_w energy_wh charge_energy_wh coverage_seconds discharging_seconds charging_seconds soc_pct_per_hour soc_coverage_seconds soc_net_decline_pct')),
  outages:array(object({
    ...times('start_at last_off_at end_at grid_returned_at confirmed_through_at'),
    ...numbers('confirmed_seconds energy_wh average_load_w peak_load_w load_coverage_seconds battery_soc_start_pct battery_soc_end_pct'),
    onset_confirmed:bool,continues_from_before_range:bool,end_reason:text
  })),
  coverage_hours:object({available:count,unavailable:count})
};
spec.components.schemas.EcoFlowState = object({
  observed_at:ecoTime,availability:{enum:['DEVICE_UNKNOWN','DEVICE_ONLINE','DEVICE_OFFLINE']},
  grid:{enum:['GRID_UNKNOWN','GRID_ON','GRID_OFF']},
  battery:{enum:['BATTERY_UNKNOWN','BATTERY_CHARGING','BATTERY_DISCHARGING','BATTERY_IDLE']},
  metrics:map({type:['number','boolean','string','array','null']}),
  quality:object({
    fresh:bool,metric_times:map(time),metric_sources:map(object({field:text,source:ecoSource})),
    grid_evidence:{anyOf:[{type:'null'},object({field:text,observed_at:time,source:ecoSource,basis:text})]},
    battery_evidence:{type:['string','null']},field_mapping_evidence:text
  })
});
spec.components.schemas.EcoFlowStatistics = object(ecoStats);
const ecoSpecs = {
  status:get('Station availability, grid and battery state and integration diagnostics',ecoResponse({
    model:text,configured:bool,state:ref('EcoFlowState'),
    diagnostics:array(object({
      ...strings('source kind code'), ...times('bucket_at first_at last_at'),
      occurrences:count,http_status:{type:['integer','null']}
    }))
  }),ecoParams.slice(0,1)),
  telemetry:get('Current normalized metrics and safe field projection',ecoResponse({
    state:ref('EcoFlowState'),projection_truncated:bool,projection_dropped_fields:count,
    fields:map(object({value:ecoScalar,observed_at:time,received_at:time,source:ecoSource,timestamp_basis:ecoClock}))
  }),ecoParams.slice(0,1)),
  history:get('Cursor-paginated field patches, newest first',ecoPage(object({
    id:text,device_id:ecoDevice,source:ecoSource,timestamp_basis:ecoClock,
    observed_at:time,received_at:time,online:{type:['boolean','null']},retained:bool,fields:map(ecoScalar)
  })),ecoPageParams),
  events:get('Cursor-paginated shadow state transitions, newest first',ecoPage(object({
    id:text,device_id:ecoDevice,at:time,observed_at:ecoTime,kind:{enum:['grid','battery','availability']},
    before_state:text,after_state:text,revision:count
  })),ecoPageParams),
  analytics:get('Energy, load, discharge and corroborated EcoFlow outages',ecoResponse({
    ...ecoRange,resolution:{enum:['samples','hour']},statistics:ref('EcoFlowStatistics'),
    hours:array(object({
      ...ecoRange,updated_at:time,
      statistics:{anyOf:[ref('EcoFlowStatistics'),object({status:{const:'sample_limit'}})]}
    }))
  }),ecoParams),
  autonomy:get('Station estimate and optional verified same-group restoration forecast',ecoResponse({
    history_truncated:bool,
    estimate:object({
      ...times('measured_at planned_restoration_at'),
      ...numbers('soc_pct load_w usable_battery_wh estimated_minutes reserve_pct recent_soc_pct_per_hour charging_eta_minutes required_minutes projected_soc_pct margin_minutes deficit_minutes surplus_minutes'),
      estimate_basis:{type:['string','null']},capacity_basis:{type:['string','null']},quality:text
    })
  }),ecoParams.slice(0,1))
};
for (const [route,operation] of Object.entries(ecoSpecs)) {
  operation.description = 'Paired Viewer session. EcoFlow runs in shadow mode and is disabled by default.';
  for (const [status,description] of [[404,'EcoFlow disabled or unknown device'],[405,'Method not allowed'],[503,'Invalid field mapping']]) {
    operation.responses[status] = {description,content:{'application/json':{schema:ref('Error')}}};
  }
  spec.paths['/v1/ecoflow/'+route] = {get:operation};
}
writeFileSync(output, JSON.stringify(spec, null, 2) + '\n');
