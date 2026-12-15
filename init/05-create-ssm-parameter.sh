#!/bin/bash
echo ">>> running create-ssm-parameter.sh"
awslocal ssm put-parameter --name /oms/dev/redis.host --value localhost --type String
awslocal ssm put-parameter --name /oms/dev/redis.port --value 6380 --type String
awslocal ssm put-parameter --name /oms/dev/cache.metadata-ttl-minutes --value 5 --type String
#awslocal ssm get-parameter-history --name /oms/dev/cache.metadata-ttl-minutes
#awslocal ssm get-parameters-by-path --path /oms/dev
#To change a value later, add --overwrite.