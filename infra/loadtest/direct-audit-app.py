import os,sys
sys.path.insert(0,'/app')
from direct_gms_audit import install,snapshot
install(int(os.environ['DIRECT_CALL_LIMIT']))
from main import app
app.add_api_route('/loadtest/audit',snapshot,methods=['GET'])
if __name__=='__main__':
 import uvicorn
 uvicorn.run(app,host='0.0.0.0',port=8000,access_log=False)
