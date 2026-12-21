import http from 'k6/http';
import {check, sleep, fail} from 'k6';
import exec from 'k6/execution';
import {Counter, Rate} from 'k6/metrics';

const base = __ENV.BASE_URL || 'http://localhost:8080';
const mode = __ENV.MODE || 'reserve';
const vus = Number(__ENV.VUS || 20);
const stock = Number(__ENV.STOCK || 10);
const duration = __ENV.DURATION || '12s';
const modes = ['health', 'catalog', 'reserve', 'workflow', 'spike', 'shed'];
if (!modes.includes(mode)) throw new Error('Unknown MODE');
export const options = {
    scenarios: mode === 'spike' ? {
        spike: {executor:'ramping-vus', startVUs:0, stages:[
            {duration:'3s',target:2}, {duration:'1s',target:vus}, {duration, target:vus}, {duration:'2s',target:0}
        ], gracefulRampDown:'5s'}
    } : {traffic:{executor:'constant-vus', vus, duration, gracefulStop:'10s'}},
    thresholds: {unexpected_errors:['rate==0'], checks:['rate==1']},
    summaryTrendStats: ['avg','med','p(95)','p(99)','max']
};

const unexpected = new Rate('unexpected_errors');
const ok = new Counter('status_200');
const soldOut = new Counter('status_409');
const rejected = new Counter('status_429');
const other = new Counter('status_other');
const reservations = new Counter('successful_reservations');
const confirmed = new Counter('confirmed_orders');
const failed = new Counter('failed_orders');
http.setResponseCallback(http.expectedStatuses(200, 409, 429));

function measured(response, allowed) {
    if(response.status===200) ok.add(1);
    else if(response.status===409) soldOut.add(1);
    else if(response.status===429) rejected.add(1);
    else other.add(1);
    const valid = allowed.includes(response.status);
    unexpected.add(!valid);
    check(response, {'expected status': () => valid});
    return valid;
}

function jsonHeaders(token, key) {
    const headers = {'Content-Type':'application/json'};
    if(token) headers.Authorization='Bearer '+token;
    if(key) headers['Idempotency-Key']=key;
    return {headers};
}

export function setup() {
    if(mode==='health') return {};
    const store = __ENV.STORE_ID || 'k6-'+Date.now();
    const product = __ENV.PRODUCT_ID || 'festival';
    const users = Math.max(vus, Number(__ENV.USERS || vus));
    const response = http.post(base+'/api/eval/setup', JSON.stringify({store_id:store,product_id:product,stock,users}),jsonHeaders());
    if(response.status!==200) fail('Evaluator setup failed: '+response.status);
    const buyers=response.json('users');
    if(!buyers || buyers.length!==users) fail('Unexpected evaluator user count');
    console.log(JSON.stringify({mode,store_id:store,product_id:product,seeded:stock,users}));
    if(mode==='catalog' || mode==='workflow'){
        let ready=false;
        for(let i=0;i<30;i++){
            const r=http.get(base+'/api/stores/'+encodeURIComponent(store)+'/products',jsonHeaders(buyers[0].token));
            if(r.status===200 && r.json().some(p=>p.product_id===product && p.available===stock)){ready=true;break;}
            sleep(.2);
        }
        if(!ready) fail('Catalog projection did not catch up');
    }
    return {store,product,buyers};
}

export default function(data) {
    if(mode==='health'){
        for(const service of ['catalog','inventory','checkout','payment','notification']){
            const r=http.get(base+'/health/'+service);
            measured(r,[200]); check(r,{'healthy':x=>x.status===200&&x.json('status')==='UP'});
        }
        sleep(.2); return;
    }
    const buyer=data.buyers[(exec.vu.idInTest-1)%data.buyers.length];
    const auth=jsonHeaders(buyer.token);
    if(mode==='catalog'){
        measured(http.get(base+'/api/stores/'+encodeURIComponent(data.store)+'/products',auth),[200]);
        sleep(.05);return;
    }
    const key='k6-'+exec.vu.idInTest+'-'+exec.scenario.iterationInTest;
    const params=jsonHeaders(buyer.token,key);
    const body=JSON.stringify({store_id:data.store,product_id:data.product,qty:1});
    const r=http.post(base+'/api/cart/reserve',body,params);
    measured(r,[200,409,429]);
    if(r.status===429){
        check(r,{'Retry-After numeric':x=>Number(x.headers['Retry-After'])>=1});
        sleep(Math.min(3,Number(r.headers['Retry-After'])||1));
        return;
    }
    if(r.status!==200){sleep(.05);return;}
    reservations.add(1);
    if(mode!=='workflow')return;
    const reservation_id=r.json('reservation_id');
    const order=http.post(base+'/api/checkout',JSON.stringify({reservation_id}),jsonHeaders(buyer.token,key));
    if(!measured(order,[200]))return;
    const id=order.json('id');
    for(let i=0;i<15;i++){
        sleep(.4);
        const state=http.get(base+'/api/orders/'+id,auth);
        if(!measured(state,[200]))return;
        const status=state.json('status');
        if(status==='CONFIRMED'){confirmed.add(1);return;}
        if(status==='FAILED'){failed.add(1);return;}
    }
    // Work may still be durable and pending when the bounded observation window ends.
    check(false,{'order settled in observation window':x=>x});
}
